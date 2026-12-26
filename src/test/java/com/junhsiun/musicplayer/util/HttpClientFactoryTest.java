package com.junhsiun.musicplayer.util;

import com.junhsiun.musicplayer.config.MusicPlayerConfig;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class HttpClientFactoryTest {
    @Test
    void 流式播放客户端不设整次请求总超时() {
        MusicPlayerConfig config = new MusicPlayerConfig();
        config.proxy = "";
        config.useSystemProxy = false;
        config.preferIpv4 = false;

        OkHttpClient streaming = HttpClientFactory.buildClient(config, true);
        OkHttpClient regular = HttpClientFactory.buildClient(config, false);

        assertEquals(0, streaming.callTimeoutMillis());
        assertEquals(10_000, streaming.connectTimeoutMillis());
        assertEquals(20_000, streaming.readTimeoutMillis());
        assertEquals(30_000, regular.callTimeoutMillis());
        assertEquals(List.of(Protocol.HTTP_1_1), streaming.protocols());
        assertFalse(regular.protocols().equals(List.of(Protocol.HTTP_1_1)));
    }

    @Test
    void Bilibili慢接口使用独立时限() {
        OkHttpClient bilibili = HttpClientFactory.createBilibiliApiClient();

        assertEquals(10_000, bilibili.connectTimeoutMillis());
        assertEquals(30_000, bilibili.readTimeoutMillis());
        assertEquals(60_000, bilibili.callTimeoutMillis());
    }
}
