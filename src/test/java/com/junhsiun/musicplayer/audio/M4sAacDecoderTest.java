package com.junhsiun.musicplayer.audio;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertThrows;

class M4sAacDecoderTest {
    @Test
    void 空输入会被拒绝() {
        assertThrows(IOException.class, () -> M4sAacDecoder.decode(
                new ByteArrayInputStream(new byte[0]), (pcm, length, rate, channels) -> {}));
    }

    @Test
    void 非MP4输入会被拒绝() {
        byte[] text = "not an m4s audio stream".getBytes(StandardCharsets.US_ASCII);
        assertThrows(IOException.class, () -> M4sAacDecoder.decode(
                new ByteArrayInputStream(text), (pcm, length, rate, channels) -> {}));
    }
}
