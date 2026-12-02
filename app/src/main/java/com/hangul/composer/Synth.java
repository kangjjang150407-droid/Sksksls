package com.hangul.composer;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** 외부 음원 없이 실시간으로 소리를 합성하는 간단한 신디사이저 + 시퀀서 엔진. */
public class Synth {
    public static final int SR = 44100;
    public static final String[] INSTRUMENTS =
            {"피아노", "신스", "오르간", "기타", "벨", "스트링", "8비트", "플루트"};
    private static final double TWO_PI = Math.PI * 2;

    static class Voice {
        boolean drum;
        int inst;        // 악기 번호 또는 드럼 번호
        double freq, phase, phase2, phase3;
        int t;           // 경과 샘플 수
        int len;         // 음 길이(샘플), 이후 릴리즈
        float gain;
        double lp, hpPrev, prevNoise;
        float[] ks; int ksIdx;   // Karplus-Strong 버퍼
        int seed = 0x9E3779B9;

        double noise() {
            seed ^= seed << 13; seed ^= seed >>> 17; seed ^= seed << 5;
            return (seed & 0xFFFFFF) / (double) 0x7FFFFF - 1.0;
        }
    }

    private final List<Voice> voices = new ArrayList<>();

    public static double midiToFreq(int midi) {
        return 440.0 * Math.pow(2, (midi - 69) / 12.0);
    }

    public static int samplesPerStep(int bpm) {
        return (int) Math.round(SR * 60.0 / bpm / 4.0);
    }

    public synchronized void clear() { voices.clear(); }

    /** 재생 중인 음을 모두 릴리즈 단계로 보낸다. */
    public synchronized void releaseAll() {
        for (Voice v : voices) if (!v.drum && v.len > v.t) v.len = v.t;
    }

    public synchronized void addVoice(Voice v) {
        if (voices.size() > 48) voices.remove(0);
        voices.add(v);
    }

    public static Voice makeNote(int inst, int midi, int lenSamples, float gain) {
        Voice v = new Voice();
        v.inst = inst;
        v.freq = midiToFreq(midi);
        v.len = lenSamples;
        v.gain = gain;
        v.seed ^= midi * 7919 + (int) System.nanoTime();
        if (inst == 3) { // 기타: Karplus-Strong
            int n = Math.max(2, (int) Math.round(SR / v.freq));
            v.ks = new float[n];
            for (int i = 0; i < n; i++) v.ks[i] = (float) v.noise();
        }
        return v;
    }

    public static Voice makeDrum(int drum, float gain) {
        Voice v = new Voice();
        v.drum = true;
        v.inst = drum;
        v.gain = gain;
        v.seed ^= drum * 104729 + (int) System.nanoTime();
        return v;
    }

    /** 곡의 해당 스텝에서 시작하는 음을 모두 발음. */
    public void triggerStep(Song song, int step) {
        int sps = samplesPerStep(song.bpm);
        for (int ti = 0; ti < song.tracks.length; ti++) {
            Song.Track t = song.tracks[ti];
            if (t.muted || t.volume <= 0.001f) continue;
            for (int r = 0; r < t.rows; r++) {
                int l = t.len[r][step];
                if (l <= 0) continue;
                if (t.type == Song.DRUM) {
                    addVoice(makeDrum(r, t.volume));
                } else {
                    float g = t.volume * (t.type == Song.BASS ? 0.32f : 0.24f);
                    addVoice(makeNote(t.instrument, t.pitchOfRow(r), l * sps - sps / 8, g));
                }
            }
        }
    }

    /** 모든 음을 n 샘플만큼 합성해서 out에 더한다. */
    public synchronized void render(float[] out, int off, int n) {
        Iterator<Voice> it = voices.iterator();
        while (it.hasNext()) {
            Voice v = it.next();
            boolean alive = true;
            for (int i = 0; i < n; i++) {
                double s = v.drum ? drumSample(v) : noteSample(v);
                if (s == Double.MAX_VALUE) { alive = false; break; }
                out[off + i] += (float) (s * v.gain);
                v.t++;
            }
            if (!alive) it.remove();
        }
    }

    private static double release(int inst) {
        switch (inst) {
            case 0: return 0.25;
            case 3: return 0.12;
            case 4: return 0.6;
            case 5: return 0.35;
            case 7: return 0.12;
            default: return 0.08;
        }
    }

    private static double saw(double ph) {
        double x = ph / TWO_PI;
        return 2 * (x - Math.floor(x)) - 1;
    }

    private double noteSample(Voice v) {
        double sec = v.t / (double) SR;
        double rel = release(v.inst);
        double relEnv = 1;
        if (v.t >= v.len) {
            double r = (v.t - v.len) / (double) SR;
            if (r > rel) return Double.MAX_VALUE;
            relEnv = 1 - r / rel;
            relEnv *= relEnv;
        }
        double p = v.phase;
        double inc = TWO_PI * v.freq / SR;
        double s, env;
        switch (v.inst) {
            case 0: { // 피아노
                env = Math.min(1, sec / 0.004) * (0.25 + 0.75 * Math.exp(-sec * 2.8));
                s = Math.sin(p) + 0.45 * Math.sin(2 * p) * Math.exp(-sec * 3)
                        + 0.22 * Math.sin(3 * p) * Math.exp(-sec * 5)
                        + 0.1 * Math.sin(4 * p) * Math.exp(-sec * 8);
                s *= 0.75;
                break;
            }
            case 1: { // 신스 (톱니파 + 로우패스)
                env = Math.min(1, sec / 0.01) * (0.7 + 0.3 * Math.exp(-sec * 6));
                double raw = 0.5 * (saw(p) + saw(v.phase2));
                v.phase2 += inc * 1.006;
                double cut = 0.08 + 0.25 * Math.exp(-sec * 5);
                v.lp += cut * (raw - v.lp);
                s = v.lp * 1.3;
                break;
            }
            case 2: { // 오르간
                env = Math.min(1, sec / 0.01);
                s = 0.6 * Math.sin(p) + 0.3 * Math.sin(2 * p) + 0.2 * Math.sin(3 * p) + 0.12 * Math.sin(4 * p);
                break;
            }
            case 3: { // 기타 (Karplus-Strong)
                env = 1;
                int n = v.ks.length;
                int i0 = v.ksIdx, i1 = (i0 + 1) % n;
                double out = v.ks[i0];
                double damp = v.t >= v.len ? 0.95 : 0.996;
                v.ks[i0] = (float) ((v.ks[i0] + v.ks[i1]) * 0.5 * damp);
                v.ksIdx = i1;
                s = out * 0.9;
                break;
            }
            case 4: { // 벨 (FM)
                env = Math.min(1, sec / 0.002) * Math.exp(-sec * 2.2);
                s = Math.sin(p + 2.2 * Math.exp(-sec * 3) * Math.sin(3.5 * p));
                break;
            }
            case 5: { // 스트링
                env = Math.min(1, sec / 0.18);
                double raw = (saw(p) + saw(v.phase2) + saw(v.phase3)) / 3;
                v.phase2 += inc * 1.004;
                v.phase3 += inc * 0.996;
                v.lp += 0.09 * (raw - v.lp);
                double vib = 1 + 0.004 * Math.sin(TWO_PI * 5.5 * sec) * Math.min(1, sec);
                inc *= vib;
                s = v.lp * 1.4;
                break;
            }
            case 6: { // 8비트 사각파
                env = Math.min(1, sec / 0.003) * (0.6 + 0.4 * Math.exp(-sec * 8));
                double x = p / TWO_PI;
                s = (x - Math.floor(x)) < 0.5 ? 0.45 : -0.45;
                break;
            }
            default: { // 플루트
                env = Math.min(1, sec / 0.06);
                double vib = 1 + 0.006 * Math.sin(TWO_PI * 5 * sec) * Math.min(1, sec * 2);
                inc *= vib;
                double breath = v.noise() * 0.04;
                s = Math.sin(p) + 0.15 * Math.sin(2 * p) + breath;
                break;
            }
        }
        v.phase = p + inc;
        if (v.phase > 1e6) { v.phase %= TWO_PI; v.phase2 %= TWO_PI; v.phase3 %= TWO_PI; }
        return s * env * relEnv;
    }

    private double drumSample(Voice v) {
        double sec = v.t / (double) SR;
        double s;
        switch (v.inst) {
            case 0: { // 킥
                if (sec > 0.5) return Double.MAX_VALUE;
                double f = 45 + 110 * Math.exp(-sec * 28);
                v.phase += TWO_PI * f / SR;
                s = Math.sin(v.phase) * Math.exp(-sec * 7) * 1.1
                        + (sec < 0.003 ? v.noise() * 0.3 : 0);
                break;
            }
            case 1: { // 스네어
                if (sec > 0.3) return Double.MAX_VALUE;
                double n = v.noise();
                double hp = n - v.prevNoise; v.prevNoise = n;
                v.phase += TWO_PI * 185 / SR;
                s = (0.5 * hp + 0.3 * n) * Math.exp(-sec * 18) + 0.5 * Math.sin(v.phase) * Math.exp(-sec * 22);
                s *= 0.8;
                break;
            }
            case 2: { // 클랩
                if (sec > 0.35) return Double.MAX_VALUE;
                double n = v.noise();
                double hp = n - v.prevNoise; v.prevNoise = n;
                double env;
                if (sec < 0.03) {
                    double ph = (sec % 0.01) / 0.01;
                    env = Math.exp(-ph * 4);
                } else env = Math.exp(-(sec - 0.03) * 14);
                s = hp * env * 0.6;
                break;
            }
            case 3:   // 닫힌 하이햇
            case 4: { // 열린 하이햇
                double dec = v.inst == 3 ? 55 : 7;
                if (sec > (v.inst == 3 ? 0.12 : 0.6)) return Double.MAX_VALUE;
                double n = v.noise();
                double hp = n - v.prevNoise; v.prevNoise = n;
                double hp2 = hp - v.hpPrev; v.hpPrev = hp;
                s = hp2 * Math.exp(-sec * dec) * 0.22;
                break;
            }
            default: { // 탐
                if (sec > 0.6) return Double.MAX_VALUE;
                double f = 110 + 70 * Math.exp(-sec * 12);
                v.phase += TWO_PI * f / SR;
                s = Math.sin(v.phase) * Math.exp(-sec * 6) * 0.8;
                break;
            }
        }
        return s;
    }

    /** 소프트 클리핑 리미터 */
    public static short toPcm(float x) {
        double y = Math.tanh(x * 1.1);
        return (short) Math.round(y * 32000);
    }

    /** 곡 전체를 오프라인 렌더링 (WAV 내보내기용). */
    public static short[] renderSong(Song song, int loops) { return renderSong(song, loops, null, 0); }

    /** vocal: 44.1kHz 보컬 (곡 첫 스텝 = 0), 반복마다 다시 겹쳐 넣는다 */
    public static short[] renderSong(Song song, int loops, float[] vocal, float vocalGain) {
        Synth syn = new Synth();
        int sps = samplesPerStep(song.bpm);
        int steps = song.steps();
        int tail = SR * 2;
        int total = sps * steps * loops + tail;
        short[] pcm = new short[total];
        float[] buf = new float[sps];
        float[] mixAll = new float[total];
        int pos = 0;
        for (int l = 0; l < loops; l++) {
            for (int st = 0; st < steps; st++) {
                syn.triggerStep(song, st);
                java.util.Arrays.fill(buf, 0);
                syn.render(buf, 0, sps);
                for (int i = 0; i < sps; i++) mixAll[pos++] = buf[i];
            }
        }
        float[] tb = new float[tail];
        syn.render(tb, 0, tail);
        for (int i = 0; i < tail; i++) mixAll[pos++] = tb[i];
        if (vocal != null) {
            int loopLen = sps * steps;
            for (int l = 0; l < loops; l++)
                for (int i = 0; i < vocal.length; i++) {
                    int o = l * loopLen + i;
                    if (o < total) mixAll[o] += vocal[i] * vocalGain;
                }
        }
        for (int i = 0; i < total; i++) pcm[i] = toPcm(mixAll[i]);
        return pcm;
    }
}
