package com.junhsiun.musicplayer.audio;

import net.sourceforge.jaad.aac.AACException;
import net.sourceforge.jaad.aac.Decoder;
import net.sourceforge.jaad.aac.SampleBuffer;
import net.sourceforge.jaad.mp4.MP4Container;
import net.sourceforge.jaad.mp4.api.AudioTrack;
import net.sourceforge.jaad.mp4.api.Movie;
import net.sourceforge.jaad.mp4.api.Track;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 顺序解码 B 站 DASH 音频使用的 fragmented MP4 ({@code .m4s}) AAC 流。
 *
 * <p>JAAD 自带的 MP4 读取器依赖普通 MP4 的 sample table，无法读取
 * {@code moof/mdat} 分片。本类只解析流式播放所需的顶层盒子、{@code moof}、
 * {@code mdat} 和 {@code trun} 样本表，把每个 AAC 访问单元立即交给原始解码器。
 * 音频数据不会整体缓存到内存。
 */
public final class M4sAacDecoder {
    private static final int MAX_INIT_BYTES = 16 * 1024 * 1024;
    private static final int MAX_MOOF_BYTES = 16 * 1024 * 1024;
    private static final int MAX_SAMPLE_BYTES = 16 * 1024 * 1024;
    /**
     * B 站分片的首尾会出现 8 字节的填充访问单元（例如 {@code 2111450014500147}）。
     * 它们不携带有效 PCM，JAAD 却会在这种帧上长时间空转，因此直接跳过。
     */
    private static final int MIN_AAC_SAMPLE_BYTES = 9;

    private M4sAacDecoder() {
    }

    /**
     * 解码到输入流结束。PCM 回调是同步的：回调返回前不会继续读取后续音频样本，
     * 因而下游可以自然地对网络流形成背压。
     */
    public static void decode(InputStream source, PcmConsumer consumer) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(consumer, "consumer");
        new Session(new BufferedInputStream(source, 64 * 1024), consumer).run();
    }

    @FunctionalInterface
    public interface PcmConsumer {
        /**
         * @param pcm       小端、有符号 16 位 PCM
         * @param length    pcm 中有效字节数
         * @param sampleRate 采样率
         * @param channels  声道数
         */
        void accept(byte[] pcm, int length, int sampleRate, int channels) throws IOException;
    }

    private static final class Session {
        private final BufferedInputStream input;
        private final PcmConsumer consumer;
        private final ByteArrayOutputStream initSegment = new ByteArrayOutputStream();
        private final List<SampleRun> pendingRuns = new ArrayList<>();
        private long position;
        private Decoder decoder;
        private SampleBuffer pcmBuffer;
        private long decodedFrames;

        private Session(BufferedInputStream input, PcmConsumer consumer) {
            this.input = input;
            this.consumer = consumer;
        }

        private void run() throws IOException {
            while (true) {
                long boxStart = position;
                BoxHeader header = readHeader();
                if (header == null) {
                    break;
                }
                long payloadSize = header.size - header.headerSize;
                switch (header.type) {
                    case "ftyp", "moov" -> {
                        if (header.size > MAX_INIT_BYTES) {
                            throw new IOException("M4S 初始化段过大");
                        }
                        byte[] payload = readBytes((int) payloadSize);
                        initSegment.write(header.raw, 0, header.headerSize);
                        initSegment.write(payload, 0, payload.length);
                    }
                    case "moof" -> {
                        if (payloadSize > MAX_MOOF_BYTES) {
                            throw new IOException("M4S 分片索引过大");
                        }
                        byte[] moof = readBytes((int) payloadSize);
                        pendingRuns.addAll(parseMoof(moof, boxStart));
                    }
                    case "mdat" -> handleMdat(boxStart + header.headerSize, payloadSize);
                    default -> skipBytes(payloadSize);
                }
            }
            if (decoder == null || decodedFrames == 0L) {
                throw new IOException("M4S 流中没有可解码的 AAC 音频");
            }
        }

        private void handleMdat(long dataStart, long payloadSize) throws IOException {
            long mdatEnd = dataStart + payloadSize;
            if (pendingRuns.isEmpty()) {
                skipBytes(payloadSize);
                return;
            }
            ensureDecoder();

            long implicitOffset = dataStart;
            for (SampleRun run : pendingRuns) {
                if (run.offset < 0L) {
                    run.offset = implicitOffset;
                }
                implicitOffset = run.offset + run.totalBytes;
            }
            pendingRuns.sort(Comparator.comparingLong(run -> run.offset));

            long cursor = dataStart;
            for (SampleRun run : pendingRuns) {
                long runEnd = run.offset + run.totalBytes;
                if (run.offset < dataStart || run.offset < cursor || runEnd > mdatEnd) {
                    throw new IOException("M4S 音频分片位置无效");
                }
                skipBytes(run.offset - cursor);
                cursor = run.offset;
                for (int sampleSize : run.sampleSizes) {
                    byte[] sample = readBytes(sampleSize);
                    cursor += sampleSize;
                    decodeSample(sample);
                }
            }
            pendingRuns.clear();
            skipBytes(mdatEnd - cursor);
        }

        private void ensureDecoder() throws IOException {
            if (decoder != null) {
                return;
            }
            if (initSegment.size() == 0) {
                throw new IOException("M4S 缺少初始化段");
            }
            try (ByteArrayInputStream raw = new ByteArrayInputStream(initSegment.toByteArray())) {
                MP4Container container = new MP4Container(raw);
                Movie movie = container.getMovie();
                if (movie == null) {
                    throw new IOException("M4S 初始化段中没有音轨信息");
                }
                List<Track> tracks = movie.getTracks(AudioTrack.AudioCodec.AAC);
                if (tracks.isEmpty() || !(tracks.getFirst() instanceof AudioTrack)) {
                    throw new IOException("M4S 中没有 AAC 音轨");
                }
                byte[] config = tracks.getFirst().getDecoderSpecificInfo();
                if (config == null || config.length == 0) {
                    throw new IOException("M4S 缺少 AAC 解码配置");
                }
                decoder = new Decoder(config);
                pcmBuffer = new SampleBuffer();
                pcmBuffer.setBigEndian(false);
            } catch (AACException exception) {
                throw new IOException("无法初始化 AAC 解码器", exception);
            }
        }

        private void decodeSample(byte[] sample) throws IOException {
            if (sample.length < MIN_AAC_SAMPLE_BYTES) {
                return;
            }
            try {
                decoder.decodeFrame(sample, pcmBuffer);
            } catch (AACException | RuntimeException exception) {
                throw new IOException("AAC 解码失败", exception);
            }
            byte[] pcm = pcmBuffer.getData();
            if (pcm.length == 0) {
                return;
            }
            pcmBuffer.setBigEndian(false);
            decodedFrames++;
            consumer.accept(pcm, pcm.length, pcmBuffer.getSampleRate(), pcmBuffer.getChannels());
        }

        private BoxHeader readHeader() throws IOException {
            int first = input.read();
            if (first < 0) {
                return null;
            }
            byte[] raw = new byte[16];
            raw[0] = (byte) first;
            readFully(input, raw, 1, 7);
            long size = u32(raw, 0);
            int headerSize = 8;
            if (size == 1L) {
                readFully(input, raw, 8, 8);
                size = u64(raw, 8);
                headerSize = 16;
            } else if (size == 0L) {
                throw new IOException("M4S 不支持未标长度的顶层盒子");
            }
            if (size < headerSize) {
                throw new IOException("M4S 盒子长度无效");
            }
            position += headerSize;
            String type = new String(raw, 4, 4, StandardCharsets.ISO_8859_1);
            return new BoxHeader(type, size, headerSize, raw);
        }

        private byte[] readBytes(int length) throws IOException {
            if (length < 0) {
                throw new IOException("M4S 长度无效");
            }
            byte[] bytes = new byte[length];
            readFully(input, bytes, 0, length);
            position += length;
            return bytes;
        }

        private void skipBytes(long length) throws IOException {
            if (length < 0L) {
                throw new IOException("M4S 跳过长度无效");
            }
            long remaining = length;
            while (remaining > 0L) {
                long skipped = input.skip(remaining);
                if (skipped <= 0L) {
                    if (input.read() < 0) {
                        throw new EOFException("M4S 流意外结束");
                    }
                    skipped = 1L;
                }
                position += skipped;
                remaining -= skipped;
            }
        }
    }

    private static List<SampleRun> parseMoof(byte[] moof, long moofStart) throws IOException {
        List<SampleRun> runs = new ArrayList<>();
        int cursor = 0;
        while (cursor + 8 <= moof.length) {
            long size = u32(moof, cursor);
            int childHeader = 8;
            if (size == 1L) {
                if (cursor + 16 > moof.length) {
                    throw new IOException("M4S moof 盒子被截断");
                }
                size = u64(moof, cursor + 8);
                childHeader = 16;
            }
            if (size < childHeader || cursor + size > moof.length) {
                throw new IOException("M4S moof 子盒子长度无效");
            }
            String type = new String(moof, cursor + 4, 4, StandardCharsets.ISO_8859_1);
            if ("traf".equals(type)) {
                parseTraf(moof, cursor + childHeader, (int) (cursor + size), moofStart, runs);
            }
            cursor += (int) size;
        }
        if (cursor != moof.length) {
            throw new IOException("M4S moof 尾部存在多余数据");
        }
        return runs;
    }

    private static void parseTraf(byte[] moof, int start, int end, long moofStart,
                                  List<SampleRun> runs) throws IOException {
        int cursor = start;
        long baseOffset = moofStart;
        int defaultSampleSize = -1;
        while (cursor + 8 <= end) {
            long size = u32(moof, cursor);
            int childHeader = 8;
            if (size == 1L) {
                if (cursor + 16 > end) {
                    throw new IOException("M4S traf 盒子被截断");
                }
                size = u64(moof, cursor + 8);
                childHeader = 16;
            }
            if (size < childHeader || cursor + size > end) {
                throw new IOException("M4S traf 子盒子长度无效");
            }
            String type = new String(moof, cursor + 4, 4, StandardCharsets.ISO_8859_1);
            int payloadStart = cursor + childHeader;
            int payloadEnd = (int) (cursor + size);
            if ("tfhd".equals(type)) {
                int p = payloadStart;
                requireBytes(p, 8, payloadEnd);
                int flags = readInt(moof, p) & 0x00ff_ffff;
                int trackId = readInt(moof, p + 4);
                if (trackId <= 0) {
                    throw new IOException("M4S 音轨编号无效");
                }
                p += 8;
                if ((flags & 0x000001) != 0) {
                    requireBytes(p, 8, payloadEnd);
                    baseOffset = readLong(moof, p);
                    p += 8;
                } else if ((flags & 0x020000) != 0) {
                    baseOffset = moofStart;
                }
                if ((flags & 0x000002) != 0) {
                    requireBytes(p, 4, payloadEnd);
                    p += 4;
                }
                if ((flags & 0x000008) != 0) {
                    requireBytes(p, 4, payloadEnd);
                    p += 4;
                }
                if ((flags & 0x000010) != 0) {
                    requireBytes(p, 4, payloadEnd);
                    defaultSampleSize = readInt(moof, p);
                    p += 4;
                    if (defaultSampleSize <= 0 || defaultSampleSize > MAX_SAMPLE_BYTES) {
                        throw new IOException("M4S 默认音频样本长度无效");
                    }
                }
                if ((flags & 0x000020) != 0) {
                    requireBytes(p, 4, payloadEnd);
                }
            } else if ("trun".equals(type)) {
                runs.add(parseTrun(moof, payloadStart, payloadEnd, baseOffset, defaultSampleSize));
            }
            cursor = payloadEnd;
        }
        if (cursor != end) {
            throw new IOException("M4S traf 尾部存在多余数据");
        }
    }

    private static SampleRun parseTrun(byte[] moof, int start, int end, long baseOffset,
                                       int defaultSampleSize) throws IOException {
        requireBytes(start, 8, end);
        int flags = readInt(moof, start) & 0x00ff_ffff;
        int count = readInt(moof, start + 4);
        if (count < 0 || count > 1_000_000) {
            throw new IOException("M4S 音频样本数量无效");
        }
        int cursor = start + 8;
        long offset = -1L;
        if ((flags & 0x000001) != 0) {
            requireBytes(cursor, 4, end);
            offset = baseOffset + readInt(moof, cursor);
            cursor += 4;
        }
        if ((flags & 0x000004) != 0) {
            requireBytes(cursor, 4, end);
            cursor += 4;
        }
        int[] sampleSizes = new int[count];
        long totalBytes = 0L;
        for (int index = 0; index < count; index++) {
            if ((flags & 0x000100) != 0) {
                requireBytes(cursor, 4, end);
                cursor += 4;
            }
            int sampleSize;
            if ((flags & 0x000200) != 0) {
                requireBytes(cursor, 4, end);
                sampleSize = readInt(moof, cursor);
                cursor += 4;
            } else {
                sampleSize = defaultSampleSize;
            }
            if (sampleSize <= 0 || sampleSize > MAX_SAMPLE_BYTES) {
                throw new IOException("M4S 音频样本长度无效");
            }
            if ((flags & 0x000400) != 0) {
                requireBytes(cursor, 4, end);
                cursor += 4;
            }
            if ((flags & 0x000800) != 0) {
                requireBytes(cursor, 4, end);
                cursor += 4;
            }
            sampleSizes[index] = sampleSize;
            totalBytes += sampleSize;
        }
        if (cursor != end) {
            throw new IOException("M4S trun 尾部存在多余数据");
        }
        return new SampleRun(offset, totalBytes, sampleSizes);
    }

    private static void requireBytes(int offset, int length, int end) throws IOException {
        if (offset < 0 || length < 0 || offset + length > end) {
            throw new IOException("M4S 索引字段被截断");
        }
    }

    private static int readInt(byte[] bytes, int offset) {
        return (bytes[offset] << 24) | ((bytes[offset + 1] & 0xff) << 16)
                | ((bytes[offset + 2] & 0xff) << 8) | (bytes[offset + 3] & 0xff);
    }

    private static long readLong(byte[] bytes, int offset) {
        return (u32(bytes, offset) << 32) | u32(bytes, offset + 4);
    }

    private static long u32(byte[] bytes, int offset) {
        return ((long) (bytes[offset] & 0xff) << 24)
                | ((long) (bytes[offset + 1] & 0xff) << 16)
                | ((long) (bytes[offset + 2] & 0xff) << 8)
                | (long) (bytes[offset + 3] & 0xff);
    }

    private static long u64(byte[] bytes, int offset) {
        return (u32(bytes, offset) << 32) | u32(bytes, offset + 4);
    }

    private static void readFully(InputStream input, byte[] buffer, int offset, int length) throws IOException {
        int remaining = length;
        int cursor = offset;
        while (remaining > 0) {
            int read = input.read(buffer, cursor, remaining);
            if (read < 0) {
                throw new EOFException("M4S 流意外结束");
            }
            cursor += read;
            remaining -= read;
        }
    }

    private record BoxHeader(String type, long size, int headerSize, byte[] raw) {
    }

    private static final class SampleRun {
        private long offset;
        private final long totalBytes;
        private final int[] sampleSizes;

        private SampleRun(long offset, long totalBytes, int[] sampleSizes) {
            this.offset = offset;
            this.totalBytes = totalBytes;
            this.sampleSizes = sampleSizes;
        }
    }
}
