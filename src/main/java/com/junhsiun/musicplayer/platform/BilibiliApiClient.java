package com.junhsiun.musicplayer.platform;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.junhsiun.musicplayer.config.MusicPlayerConfig;
import com.junhsiun.musicplayer.config.MusicPlayerConfigManager;
import com.junhsiun.musicplayer.model.SearchEntry;
import com.junhsiun.musicplayer.model.TrackInfo;
import com.junhsiun.musicplayer.util.HttpClientFactory;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Bilibili 精简客户端：支持 GD Studio 或字段/参数兼容的自建网关，只负责搜索和取播放直链。
 */
public final class BilibiliApiClient {
    public static final String API_URL = MusicPlayerConfig.DEFAULT_BILIBILI_API_URL;
    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final Pattern BVID_PATTERN = Pattern.compile("^[Bb][Vv][A-Za-z0-9]{10}$");
    private static final int MAX_CACHED_TRACKS = 256;
    private static final int URL_REQUEST_ATTEMPTS = 2;
    private static final long URL_RETRY_DELAY_MILLIS = 750L;

    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "musicplayer-bilibili-http");
        thread.setDaemon(true);
        return thread;
    });

    private final ApiTransport transport;
    private final RequestThrottle throttle;
    private final Sleeper sleeper;
    private final Map<String, BilibiliTrack> metadata = Collections.synchronizedMap(
            new LinkedHashMap<>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, BilibiliTrack> eldest) {
                    return size() > MAX_CACHED_TRACKS;
                }
            });

    public BilibiliApiClient() {
        this(new OkHttpTransport(), new SlidingWindowThrottle(), Thread::sleep);
    }

    BilibiliApiClient(ApiTransport transport, RequestThrottle throttle, Sleeper sleeper) {
        this.transport = Objects.requireNonNull(transport, "transport");
        this.throttle = Objects.requireNonNull(throttle, "throttle");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
    }

    public static boolean isBilibiliId(String id) {
        return id != null && BVID_PATTERN.matcher(id.trim()).matches();
    }

    public CompletableFuture<List<SearchEntry>> searchSongs(String keyword) {
        return searchSongs(keyword, 1);
    }

    public CompletableFuture<List<SearchEntry>> searchSongs(String keyword, int page) {
        int limit = Math.max(1, MusicPlayerConfigManager.get().searchLimit);
        return CompletableFuture.supplyAsync(() -> searchSongsSync(keyword, limit, page), EXECUTOR);
    }

    List<SearchEntry> searchSongsSync(String keyword, int limit) {
        return searchSongsSync(keyword, limit, 1);
    }

    List<SearchEntry> searchSongsSync(String keyword, int limit, int page) {
        String normalized = keyword == null ? "" : keyword.trim();
        if (normalized.isEmpty()) {
            return List.of();
        }
        JsonElement root = requestJson(
                "types", "search",
                "source", "bilibili",
                "name", normalized,
                "count", Integer.toString(Math.max(1, limit)),
                "pages", Integer.toString(Math.max(1, page))
        );
        if (!root.isJsonArray()) {
            throw new IllegalStateException("Bilibili 搜索返回格式异常");
        }

        List<SearchEntry> entries = new ArrayList<>();
        JsonArray rows = root.getAsJsonArray();
        for (JsonElement element : rows) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject row = element.getAsJsonObject();
            String id = str(row, "id").trim();
            if (!isBilibiliId(id)) {
                continue;
            }
            String title = str(row, "name").trim();
            String artist = joinArtists(row);
            String coverUrl = normalizeCoverUrl(str(row, "pic_id"));
            metadata.put(id, new BilibiliTrack(id, title, artist, coverUrl));
            entries.add(new SearchEntry(
                    id,
                    title,
                    artist,
                    "/music play song " + id,
                    ""
            ));
        }
        return List.copyOf(entries);
    }

    public CompletableFuture<TrackInfo> resolveSong(String songId) {
        return CompletableFuture.supplyAsync(() -> resolveSongSync(songId), EXECUTOR);
    }

    TrackInfo resolveSongSync(String songId) {
        if (!isBilibiliId(songId)) {
            throw new IllegalArgumentException("无效的 Bilibili BV 号");
        }
        String id = songId.trim();
        JsonObject audio = requestAudio(id);
        String url = str(audio, "url").trim();
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw new IllegalStateException("Bilibili 暂未返回可播放链接，请稍后重试");
        }

        BilibiliTrack cached = metadata.get(id);
        String title = cached != null && !cached.title().isBlank() ? cached.title() : id;
        String artist = cached != null && !cached.artist().isBlank() ? cached.artist() : "Bilibili";
        String coverUrl = cached == null ? "" : cached.coverUrl();
        // 搜索和取直链接口都不提供时长；不把估算值当成真实时长，播放结束由客户端流解码到末尾后上报。
        return new TrackInfo(id, title, artist, "", coverUrl, List.of(url), 0L);
    }

    private JsonObject requestAudio(String id) {
        for (int attempt = 0; attempt < URL_REQUEST_ATTEMPTS; attempt++) {
            JsonElement root = requestJson(
                    "types", "url",
                    "source", "bilibili",
                    "id", id,
                    "br", "192"
            );
            if (root.isJsonObject()) {
                JsonObject object = root.getAsJsonObject();
                String url = str(object, "url").trim();
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    return object;
                }
            }
            if (attempt + 1 < URL_REQUEST_ATTEMPTS) {
                try {
                    sleeper.pause(URL_RETRY_DELAY_MILLIS);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Bilibili 请求已中断", exception);
                }
            }
        }
        throw new IllegalStateException("Bilibili 暂未返回可播放链接，请稍后重试");
    }

    private JsonElement requestJson(String... queryPairs) {
        try {
            throttle.acquire();
            return transport.get(queryPairs);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Bilibili 请求已中断", exception);
        } catch (IOException exception) {
            throw new IllegalStateException(exception.getMessage(), exception);
        }
    }

    private static String joinArtists(JsonObject row) {
        JsonElement artists = row.get("artist");
        if (artists == null || artists.isJsonNull()) {
            return "";
        }
        if (artists.isJsonArray()) {
            List<String> names = new ArrayList<>();
            for (JsonElement artist : artists.getAsJsonArray()) {
                if (artist.isJsonPrimitive()) {
                    String name = artist.getAsString().trim();
                    if (!name.isEmpty()) {
                        names.add(name);
                    }
                }
            }
            return String.join(" / ", names);
        }
        return artists.isJsonPrimitive() ? artists.getAsString().trim() : "";
    }

    static String normalizeCoverUrl(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            return "";
        }
        if (value.startsWith("//")) {
            return "https:" + value;
        }
        if (value.startsWith("https://") || value.startsWith("http://")) {
            return value;
        }
        return "https://" + value;
    }

    private static String str(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    private record BilibiliTrack(String id, String title, String artist, String coverUrl) {
    }

    @FunctionalInterface
    interface ApiTransport {
        JsonElement get(String... queryPairs) throws IOException;
    }

    @FunctionalInterface
    interface RequestThrottle {
        void acquire() throws InterruptedException;
    }

    @FunctionalInterface
    interface Sleeper {
        void pause(long millis) throws InterruptedException;
    }

    /** 文档公布的限制：10 秒内最多 5 次，60 秒内最多 10 次。 */
    private static final class SlidingWindowThrottle implements RequestThrottle {
        private static final long WINDOW_10_SECONDS = TimeUnit.SECONDS.toNanos(10);
        private static final long WINDOW_60_SECONDS = TimeUnit.MINUTES.toNanos(1);
        private final ArrayDeque<Long> requestTimes = new ArrayDeque<>();

        @Override
        public void acquire() throws InterruptedException {
            while (true) {
                long waitNanos;
                synchronized (this) {
                    long now = System.nanoTime();
                    while (!requestTimes.isEmpty()
                            && now - requestTimes.peekFirst() >= WINDOW_60_SECONDS) {
                        requestTimes.removeFirst();
                    }
                    waitNanos = 0L;
                    if (requestTimes.size() >= 10) {
                        waitNanos = Math.max(waitNanos,
                                requestTimes.peekFirst() + WINDOW_60_SECONDS - now);
                    }
                    if (requestTimes.size() >= 5) {
                        int skip = requestTimes.size() - 5;
                        long fifthNewest = 0L;
                        for (long timestamp : requestTimes) {
                            if (skip-- == 0) {
                                fifthNewest = timestamp;
                                break;
                            }
                        }
                        long age = now - fifthNewest;
                        if (age < WINDOW_10_SECONDS) {
                            waitNanos = Math.max(waitNanos, WINDOW_10_SECONDS - age);
                        }
                    }
                    if (waitNanos <= 0L) {
                        requestTimes.addLast(now);
                        return;
                    }
                }
                TimeUnit.NANOSECONDS.sleep(waitNanos + TimeUnit.MILLISECONDS.toNanos(1));
            }
        }
    }

    private static final class OkHttpTransport implements ApiTransport {
        @Override
        public JsonElement get(String... queryPairs) throws IOException {
            String configured = MusicPlayerConfigManager.get().bilibiliApiBaseUrl;
            String apiUrl = configured == null || configured.isBlank() ? API_URL : configured.trim();
            HttpUrl parsed = HttpUrl.parse(apiUrl);
            if (parsed == null) {
                throw new IOException("Bilibili API 地址无效");
            }
            HttpUrl.Builder url = parsed.newBuilder();
            for (int index = 0; index + 1 < queryPairs.length; index += 2) {
                url.addQueryParameter(queryPairs[index], queryPairs[index + 1]);
            }
            Request request = new Request.Builder()
                    .url(url.build())
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Referer", "https://music.gdstudio.xyz/")
                    .get()
                    .build();
            OkHttpClient client = HttpClientFactory.createBilibiliApiClient();
            try (Response response = client.newCall(request).execute()) {
                if (!response.isSuccessful()) {
                    int code = response.code();
                    if (code == 429) {
                        throw new IOException("Bilibili 接口限流（HTTP 429），请稍后再试");
                    }
                    if (code == 503) {
                        throw new IOException("Bilibili 接口繁忙（HTTP 503），请稍后再试");
                    }
                    throw new IOException("Bilibili 接口请求失败（HTTP " + code + "）");
                }
                if (response.body() == null) {
                    throw new IOException("Bilibili 接口返回空响应");
                }
                return JsonParser.parseString(response.body().string());
            }
        }
    }
}
