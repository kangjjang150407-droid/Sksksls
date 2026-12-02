package com.hangul.composer;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** 휴대폰에 있는 오디오 파일(mp3, m4a, wav, ogg, 녹음 파일 등)을 모노 PCM으로 디코딩 */
public class AudioDecoder {

    public static class Decoded {
        public float[] samples;
        public int sampleRate;
        public boolean truncated;
    }

    public static Decoded decode(Context ctx, Uri uri, int maxSeconds) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            ex.setDataSource(ctx, uri, null);
            int trackIdx = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) { trackIdx = i; fmt = f; break; }
            }
            if (trackIdx < 0) throw new Exception("오디오 트랙을 찾을 수 없어요");
            ex.selectTrack(trackIdx);
            String mime = fmt.getString(MediaFormat.KEY_MIME);
            int sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            int pcmEnc = AudioFormat.ENCODING_PCM_16BIT;

            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(fmt, null, null, 0);
            codec.start();

            float[] out = new float[sr * 10];
            int n = 0;
            long maxFrames = (long) sr * maxSeconds;
            boolean truncated = false;
            boolean inputDone = false, outputDone = false;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (!outputDone) {
                if (!inputDone) {
                    int ib = codec.dequeueInputBuffer(10000);
                    if (ib >= 0) {
                        ByteBuffer buf = codec.getInputBuffer(ib);
                        int size = ex.readSampleData(buf, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(ib, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(ib, 0, size, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int ob = codec.dequeueOutputBuffer(info, 10000);
                if (ob == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) pcmEnc = of.getInteger(MediaFormat.KEY_PCM_ENCODING);
                    maxFrames = (long) sr * maxSeconds;
                } else if (ob >= 0) {
                    // 버퍼마다 실제 출력 형식을 다시 확인 (일부 기기는 형식 변경 알림 없이 바뀜)
                    try {
                        MediaFormat of = codec.getOutputFormat(ob);
                        if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                        if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                        if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) pcmEnc = of.getInteger(MediaFormat.KEY_PCM_ENCODING);
                        maxFrames = (long) sr * maxSeconds;
                    } catch (Exception ignored) { }
                    ByteBuffer buf = codec.getOutputBuffer(ob);
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset);
                        buf.limit(info.offset + info.size);
                        buf.order(ByteOrder.LITTLE_ENDIAN);
                        int bytesPer = pcmEnc == AudioFormat.ENCODING_PCM_FLOAT ? 4 : 2;
                        int frames = info.size / (bytesPer * ch);
                        if (n + frames > out.length) {
                            float[] bigger = new float[Math.max(out.length * 2, n + frames)];
                            System.arraycopy(out, 0, bigger, 0, n);
                            out = bigger;
                        }
                        for (int i = 0; i < frames; i++) {
                            float sum = 0;
                            for (int c = 0; c < ch; c++)
                                sum += bytesPer == 4 ? buf.getFloat() : buf.getShort() / 32768f;
                            out[n++] = sum / ch;
                        }
                    }
                    codec.releaseOutputBuffer(ob, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
                    if (n >= maxFrames) { truncated = !inputDone; outputDone = true; }
                }
            }
            Decoded d = new Decoded();
            int len = (int) Math.min(n, maxFrames);
            d.samples = new float[len];
            System.arraycopy(out, 0, d.samples, 0, len);
            d.sampleRate = sr;
            d.truncated = truncated;
            return d;
        } finally {
            if (codec != null) { try { codec.stop(); } catch (Exception ignored) { } codec.release(); }
            ex.release();
        }
    }
}
