package com.junhsiun.musicplayer.platform;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.junhsiun.musicplayer.model.SearchEntry;
import com.junhsiun.musicplayer.model.TrackInfo;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BilibiliApiClientTest {
    private static final String BV = "BV1JHLUz4EUy";

    @Test
    void 搜索结果映射并缓存点歌所需元数据() {
        List<Map<String, String>> requests = new ArrayList<>();
        JsonElement search = JsonParser.parseString("""
                [
                  {"id":"BV1JHLUz4EUy","name":"春日影","artist":["歌手A","歌手B"],"pic_id":"//i2.hdslb.com/a.jpg"},
                  {"id":"","name":"无 ID 条目","artist":["UP"],"pic_id":""},
                  {"id":"BV1Ex4y1z7FU","name":"重制版","artist":["UP主"],"pic_id":"https://archive.example/b.jpg"}
                ]
                """);
        JsonElement audio = JsonParser.parseString("""
                {"url":"https://music-proxy.example/audio/123.m4s?token=x","br":192,"size":6500}
                """);
        BilibiliApiClient client = new BilibiliApiClient((String... pairs) -> {
            Map<String, String> params = params(pairs);
            requests.add(params);
            return "search".equals(params.get("types")) ? search : audio;
        }, () -> {}, millis -> {});

        List<SearchEntry> entries = client.searchSongsSync("春日影", 3);

        assertEquals(2, entries.size());
        SearchEntry first = entries.getFirst();
        assertEquals(BV, first.id());
        assertEquals("春日影", first.title());
        assertEquals("歌手A / 歌手B", first.subtitle());
        assertEquals("/music play song " + BV, first.titleCommand());
        assertTrue(requests.stream().anyMatch(request -> "search".equals(request.get("types"))
                && "bilibili".equals(request.get("source"))
                && "3".equals(request.get("count"))
                && "1".equals(request.get("pages"))));

        TrackInfo track = client.resolveSongSync(BV);
        assertEquals(BV, track.id());
        assertEquals("春日影", track.title());
        assertEquals("歌手A / 歌手B", track.artist());
        assertEquals("https://i2.hdslb.com/a.jpg", track.coverUrl());
        assertEquals("https://archive.example/b.jpg", client.resolveSongSync("BV1Ex4y1z7FU").coverUrl());
        assertEquals("https://music-proxy.example/audio/123.m4s?token=x", track.sourceUrls().getFirst());
        assertEquals(0L, track.durationMillis());
        Map<String, String> audioRequest = requests.stream()
                .filter(request -> "url".equals(request.get("types")))
                .findFirst()
                .orElseThrow();
        assertEquals(BV, audioRequest.get("id"));
        assertEquals("bilibili", audioRequest.get("source"));
        assertEquals("192", audioRequest.get("br"));
    }

    @Test
    void 搜索页码会传递给上游接口() {
        List<Map<String, String>> requests = new ArrayList<>();
        BilibiliApiClient client = new BilibiliApiClient((String... pairs) -> {
            requests.add(params(pairs));
            return JsonParser.parseString("[]");
        }, () -> {}, millis -> {});

        assertTrue(client.searchSongsSync("春日影", 8, 3).isEmpty());

        assertEquals(1, requests.size());
        assertEquals("3", requests.getFirst().get("pages"));
        assertEquals("8", requests.getFirst().get("count"));
    }

    @Test
    void 空直链会重试一次然后给出明确错误() {
        AtomicInteger calls = new AtomicInteger();
        List<Long> delays = new ArrayList<>();
        JsonElement empty = JsonParser.parseString("""
                {"url":"","br":-1,"size":0,"from":"music.gdstudio.xyz"}
                """);
        BilibiliApiClient client = new BilibiliApiClient((String... pairs) -> {
            calls.incrementAndGet();
            return empty;
        }, () -> {}, delays::add);

        IllegalStateException exception = assertThrows(IllegalStateException.class, () -> client.resolveSongSync(BV));

        assertEquals(2, calls.get());
        assertEquals(List.of(750L), delays);
        assertTrue(exception.getMessage().contains("暂未返回可播放链接"));
    }

    @Test
    void 首次空直链后第二次成功() {
        AtomicInteger calls = new AtomicInteger();
        JsonElement empty = JsonParser.parseString("{\"url\":\"\",\"br\":-1,\"size\":0}");
        JsonElement audio = JsonParser.parseString("""
                {"url":"https://music-proxy.example/a.m4s","br":128,"size":1000}
                """);
        BilibiliApiClient client = new BilibiliApiClient((String... pairs) ->
                calls.getAndIncrement() == 0 ? empty : audio, () -> {}, millis -> {});

        TrackInfo track = client.resolveSongSync(BV);

        assertEquals("https://music-proxy.example/a.m4s", track.sourceUrls().getFirst());
        assertEquals(0L, track.durationMillis());
        assertEquals(2, calls.get());
    }

    @Test
    void 校验BV号并拒绝无效输入() {
        AtomicInteger calls = new AtomicInteger();
        BilibiliApiClient client = new BilibiliApiClient((String... pairs) -> {
            calls.incrementAndGet();
            return JsonParser.parseString("{}");
        }, () -> {}, millis -> {});

        assertTrue(BilibiliApiClient.isBilibiliId(BV));
        assertTrue(BilibiliApiClient.isBilibiliId("bv1JHLUz4EUy"));
        assertFalse(BilibiliApiClient.isBilibiliId("3347088459"));
        assertFalse(BilibiliApiClient.isBilibiliId("BV123"));
        assertThrows(IllegalArgumentException.class, () -> client.resolveSongSync("3347088459"));
        assertEquals(0, calls.get());
    }

    @Test
    void 封面地址补全为HTTPS() {
        assertEquals("https://i2.hdslb.com/a.jpg", BilibiliApiClient.normalizeCoverUrl("//i2.hdslb.com/a.jpg"));
        assertEquals("https://archive.example/a.jpg", BilibiliApiClient.normalizeCoverUrl("https://archive.example/a.jpg"));
        assertEquals("", BilibiliApiClient.normalizeCoverUrl(null));
    }

    private static Map<String, String> params(String... pairs) {
        Map<String, String> result = new LinkedHashMap<>();
        for (int index = 0; index + 1 < pairs.length; index += 2) {
            result.put(pairs[index], pairs[index + 1]);
        }
        return result;
    }
}
