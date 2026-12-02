package com.hangul.composer;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

/** 항상 돌아가는 오디오 스레드. 재생 중이면 시퀀서가 스텝을 진행하고, 미리듣기 음도 함께 섞는다. */
public class AudioEngine implements Runnable {
    private static final int CHUNK = 256;

    private final Synth synth = new Synth();
    private volatile Song song;
    private volatile boolean alive;
    private volatile boolean playing;
    private volatile boolean startRequest;
    private Thread thread;
    private AudioTrack track;

    private int curStep;
    private double samplesToNext;
    private long framesWritten;

    // 재생 위치 표시용 링 버퍼: (프레임 위치, 스텝)
    private final long[] markFrame = new long[512];
    private final int[] markStep = new int[512];
    private int markHead = 0;

    public AudioEngine(Song song) { this.song = song; }

    public void setSong(Song s) { song = s; }

    public synchronized void start() {
        if (alive) return;
        alive = true;
        thread = new Thread(this, "audio");
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    public void stopEngine() {
        alive = false;
        playing = false;
        Thread t = thread;
        if (t != null) {
            try { t.join(800); } catch (InterruptedException ignored) { }
        }
        thread = null;
    }

    public void play() { startRequest = true; playing = true; }

    public void stop() { playing = false; synth.releaseAll(); }

    public boolean isPlaying() { return playing; }

    public void preview(Synth.Voice v) { synth.addVoice(v); }

    /** 현재 소리가 나고 있는 스텝 (재생 중이 아니면 -1) */
    public int currentStep() {
        AudioTrack t = track;
        if (!playing || t == null) return -1;
        long head;
        try { head = t.getPlaybackHeadPosition() & 0xFFFFFFFFL; } catch (Exception e) { return -1; }
        synchronized (markFrame) {
            long best = -1; int step = -1;
            for (int i = 0; i < markFrame.length; i++) {
                if (markStep[i] < 0) continue;
                long f = markFrame[i];
                if (f <= head && f > best) { best = f; step = markStep[i]; }
            }
            return step;
        }
    }

    @Override
    public void run() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
        int minBuf = AudioTrack.getMinBufferSize(Synth.SR, AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        int bufBytes = Math.max(minBuf, CHUNK * 2 * 4);
        try {
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(Synth.SR)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(bufBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            track.play();
        } catch (Exception e) {
            alive = false;
            return;
        }
        synchronized (markFrame) { java.util.Arrays.fill(markStep, -1); }
        framesWritten = 0;
        float[] mix = new float[CHUNK];
        short[] pcm = new short[CHUNK];
        while (alive) {
            java.util.Arrays.fill(mix, 0);
            int pos = 0;
            while (pos < CHUNK) {
                Song s = song;
                if (startRequest) {
                    startRequest = false;
                    curStep = 0;
                    samplesToNext = 0;
                }
                if (playing && samplesToNext <= 0) {
                    if (curStep >= s.steps()) curStep = 0;
                    synth.triggerStep(s, curStep);
                    synchronized (markFrame) {
                        markFrame[markHead] = framesWritten + pos;
                        markStep[markHead] = curStep;
                        markHead = (markHead + 1) % markFrame.length;
                    }
                    curStep = (curStep + 1) % s.steps();
                    samplesToNext += Synth.SR * 60.0 / s.bpm / 4.0;
                }
                int n = CHUNK - pos;
                if (playing) n = (int) Math.max(1, Math.min(n, Math.ceil(samplesToNext)));
                synth.render(mix, pos, n);
                if (playing) samplesToNext -= n;
                pos += n;
            }
            for (int i = 0; i < CHUNK; i++) pcm[i] = Synth.toPcm(mix[i]);
            int w = track.write(pcm, 0, CHUNK);
            if (w < 0) break;
            framesWritten += CHUNK;
        }
        try { track.stop(); } catch (Exception ignored) { }
        track.release();
        track = null;
        synth.clear();
    }
}
