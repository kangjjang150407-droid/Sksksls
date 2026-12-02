package com.hangul.composer;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** 외부 음원 없이 실시간으로 소리를 합성하는 간단한 신디사이저 + 시퀀서 엔진. */
public class Synth {
    public static final int SR = 44100;
    /** 악기 목록 (번호는 저장 파일과 호환되도록 뒤에만 추가) */
    public static final String[] INSTRUMENTS = {
            "피아노", "신스", "오르간", "기타", "벨", "스트링", "8비트", "플루트",
            "일렉피아노", "하프시코드", "뮤직박스", "마림바", "실로폰", "하프", "일렉기타",
            "바이올린", "첼로", "트럼펫", "색소폰", "클라리넷", "아코디언",
            "신스패드", "신스리드", "합창(아~)", "가야금", "대금", "해금", "오카리나", "칼림바",
            "신스베이스", "우드베이스"};

    /** 고르기 쉽도록 분류 */
    public static final String[][] CATEGORIES = {
            {"🎹 건반", "0,8,9,2,20"},
            {"🎸 기타·현", "3,14,13,15,16,5"},
            {"🎺 관악기", "7,17,18,19,27"},
            {"🔔 타건·벨", "4,10,11,12,28"},
            {"🎛 신스", "1,21,22,6,29"},
            {"🎤 목소리", "23"},
            {"🇰🇷 국악기", "24,25,26"},
            {"🎻 베이스", "30"},
    };

    /** 스피너에 보여 줄 순서 (악기 번호 목록) */
    public static int[] displayOrder() {
        java.util.List<Integer> l = new java.util.ArrayList<>();
        for (String[] c : CATEGORIES) for (String n : c[1].split(",")) l.add(Integer.parseInt(n.trim()));
        int[] a = new int[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i);
        return a;
    }

    public static String displayName(int inst) {
        for (String[] c : CATEGORIES)
            for (String n : c[1].split(","))
                if (Integer.parseInt(n.trim()) == inst) return c[0].substring(0, c[0].indexOf(' ')) + " " + INSTRUMENTS[inst];
        return INSTRUMENTS[inst];
    }

    /** 악기별 음량 보정 */
    private static final float[] INST_GAIN = {
            1.0f, 0.9f, 0.8f, 2.2f, 0.9f, 1.0f, 0.8f, 0.8f,
            1.0f, 2.4f, 1.2f, 1.0f, 1.3f, 2.6f, 1.4f,
            0.7f, 0.75f, 0.7f, 1.8f, 0.9f, 0.8f,
            1.7f, 0.8f, 0.9f, 0.9f, 0.8f, 0.7f, 0.7f, 1.0f,
            1.8f, 0.9f};

    private static boolean isKS(int inst) { return inst == 3 || inst == 9 || inst == 13 || inst == 14; }
    private static final double TWO_PI = Math.PI * 2;

    static class Voice {
        boolean drum;
        int inst;        // 악기 번호 또는 드럼 번호
        double freq, phase, phase2, phase3;
        int t;           // 경과 샘플 수
        int len;         // 음 길이(샘플), 이후 릴리즈
        float gain;
        double lp, lp2, hpPrev, prevNoise;
        float[] harm;    // 합창용 배음 세기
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
        v.gain = gain * (inst >= 0 && inst < INST_GAIN.length ? INST_GAIN[inst] : 1f);
        v.seed ^= midi * 7919 + (int) System.nanoTime();
        if (isKS(inst)) { // 기타·하프·하프시코드·일렉기타: Karplus-Strong 현 모델
            int n = Math.max(2, (int) Math.round(SR / v.freq));
            v.ks = new float[n];
            for (int i = 0; i < n; i++) v.ks[i] = (float) v.noise();
            if (inst == 13) { // 하프: 부드러운 튕김
                for (int pass = 0; pass < 3; pass++)
                    for (int i = 1; i < n; i++) v.ks[i] = 0.5f * (v.ks[i] + v.ks[i - 1]);
            }
        }
        if (inst == 23) { // 합창: 모음 '아' 포먼트로 배음 세기 계산
            v.harm = new float[12];
            for (int h = 1; h <= 12; h++) {
                double f = v.freq * h;
                double a = Math.exp(-Math.pow((f - 750) / 260, 2)) + 0.6 * Math.exp(-Math.pow((f - 1200) / 300, 2))
                        + 0.25 * Math.exp(-Math.pow((f - 2600) / 400, 2)) + 0.08 / h;
                v.harm[h - 1] = (float) (f < SR / 2.2 ? a : 0);
            }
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
                    float g = t.volume * (t.type == Song.BASS ? 0.32f : t.type == Song.INST ? 0.2f : 0.24f);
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
            case 0: case 8: return 0.25;
            case 3: case 9: case 14: return 0.12;
            case 13: case 24: case 30: return 0.3;
            case 4: case 10: case 11: case 12: case 28: return 0.6;
            case 5: case 15: case 16: return 0.3;
            case 21: return 0.8;
            case 23: return 0.35;
            case 7: case 19: case 25: case 26: case 27: return 0.15;
            default: return 0.08;
        }
    }

    private static double sq(double ph, double duty) {
        double x = ph / TWO_PI;
        return (x - Math.floor(x)) < duty ? 1 : -1;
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
            case 8: { // 일렉피아노 (FM)
                env = Math.min(1, sec / 0.002) * Math.exp(-sec * 1.3);
                double idx = 1.1 * Math.exp(-sec * 4) + 0.2;
                s = Math.sin(p + idx * Math.sin(p)) + 0.2 * Math.sin(14 * p) * Math.exp(-sec * 35);
                s *= 0.8;
                break;
            }
            case 9: case 13: case 14: { // 하프시코드 / 하프 / 일렉기타 (현 모델)
                env = 1;
                int n = v.ks.length;
                int i0 = v.ksIdx, i1 = (i0 + 1) % n;
                double out = v.ks[i0];
                boolean off = v.t >= v.len;
                double a = v.inst == 9 ? 0.8 : 0.5;
                double damp = off ? 0.96 : (v.inst == 13 ? 0.9985 : v.inst == 14 ? 0.9992 : 0.997);
                v.ks[i0] = (float) ((v.ks[i0] * a + v.ks[i1] * (1 - a)) * damp);
                v.ksIdx = i1;
                if (v.inst == 14) { // 일렉기타: 디스토션 + 톤
                    double dist = Math.tanh(out * 6) * 0.45;
                    v.lp += 0.25 * (dist - v.lp);
                    s = v.lp;
                } else s = out * (v.inst == 13 ? 1.0 : 0.7);
                break;
            }
            case 10: { // 뮤직박스
                env = Math.min(1, sec / 0.001) * Math.exp(-sec * 2.5);
                s = Math.sin(p) + 0.4 * Math.sin(4 * p) * Math.exp(-sec * 6) + 0.15 * Math.sin(7.1 * p) * Math.exp(-sec * 14);
                s *= 0.7;
                break;
            }
            case 11: { // 마림바
                env = Math.min(1, sec / 0.002);
                s = Math.sin(p) * Math.exp(-sec * 4.5) + 0.35 * Math.sin(3.9 * p) * Math.exp(-sec * 22)
                        + 0.1 * Math.sin(9.2 * p) * Math.exp(-sec * 45);
                break;
            }
            case 12: { // 실로폰
                env = Math.min(1, sec / 0.001) * Math.exp(-sec * 5);
                s = Math.sin(p) + 0.5 * Math.sin(3 * p) * Math.exp(-sec * 10) + 0.25 * Math.sin(6.2 * p) * Math.exp(-sec * 20);
                s *= 0.7;
                break;
            }
            case 15: case 16: { // 바이올린 / 첼로
                boolean vn = v.inst == 15;
                env = Math.min(1, sec / (vn ? 0.07 : 0.1));
                inc *= 1 + (vn ? 0.006 : 0.005) * Math.sin(TWO_PI * (vn ? 6 : 5) * sec) * Math.min(1, Math.max(0, (sec - 0.15) * 3));
                double raw = saw(p) + 0.02 * v.noise();
                v.lp += (vn ? 0.22 : 0.11) * (raw - v.lp);
                v.lp2 += 0.6 * (v.lp - v.lp2);
                s = v.lp2 * 1.3;
                break;
            }
            case 17: { // 트럼펫
                double att = Math.min(1, sec / 0.03);
                env = att * (0.85 + 0.15 * Math.exp(-sec * 5));
                inc *= 1 - 0.02 * Math.exp(-sec * 30);
                double cut = 0.06 + 0.3 * att * (0.6 + 0.4 * Math.exp(-sec * 3));
                v.lp += cut * (saw(p) - v.lp);
                s = v.lp * 1.4;
                break;
            }
            case 18: { // 색소폰
                env = Math.min(1, sec / 0.04);
                inc *= 1 + 0.004 * Math.sin(TWO_PI * 5 * sec) * Math.min(1, Math.max(0, (sec - 0.25) * 3));
                double raw = 0.6 * saw(p) + 0.24 * sq(p, 0.5) + 0.04 * v.noise();
                v.lp += 0.17 * (raw - v.lp);
                s = v.lp * 1.3;
                break;
            }
            case 19: { // 클라리넷 (홀수 배음)
                env = Math.min(1, sec / 0.04);
                inc *= 1 + 0.002 * Math.sin(TWO_PI * 5 * sec);
                s = Math.sin(p) + 0.35 * Math.sin(3 * p) + 0.2 * Math.sin(5 * p) + 0.1 * Math.sin(7 * p) + 0.015 * v.noise();
                s *= 0.65;
                break;
            }
            case 20: { // 아코디언
                env = Math.min(1, sec / 0.03) * (1 + 0.08 * Math.sin(TWO_PI * 6 * sec));
                double raw = 0.5 * (sq(p, 0.3) + sq(v.phase2, 0.3));
                v.phase2 += inc * 1.004;
                v.lp += 0.2 * (raw - v.lp);
                s = v.lp * 0.7;
                break;
            }
            case 21: { // 신스패드
                env = Math.min(1, sec / 0.4);
                double raw = (saw(p) + saw(v.phase2) + saw(v.phase3)) / 3;
                v.phase2 += inc * 1.005;
                v.phase3 += inc * 0.995;
                double cut = 0.035 + 0.02 * Math.sin(TWO_PI * 0.3 * sec);
                v.lp += cut * (raw - v.lp);
                v.lp2 += cut * (v.lp - v.lp2);
                s = v.lp2 * 2.2;
                break;
            }
            case 22: { // 신스리드
                env = Math.min(1, sec / 0.01);
                inc *= 1 + 0.005 * Math.sin(TWO_PI * 5.5 * sec) * Math.min(1, Math.max(0, (sec - 0.3) * 3));
                double raw = 0.5 * saw(p) + 0.5 * sq(v.phase2, 0.5);
                v.phase2 += inc * 1.003;
                v.lp += 0.3 * (raw - v.lp);
                s = v.lp * 0.9;
                break;
            }
            case 23: { // 합창 "아~"
                env = Math.min(1, sec / 0.15);
                inc *= 1 + 0.005 * Math.sin(TWO_PI * 5 * sec) * Math.min(1, sec * 2);
                // sin(h·p)를 점화식으로 계산 (sin 한 번 + cos 한 번)
                double s1 = Math.sin(p), c2 = 2 * Math.cos(p), sPrev = 0, sCur = s1, acc = 0;
                for (int h = 0; h < v.harm.length; h++) {
                    acc += v.harm[h] * sCur;
                    double sNext = c2 * sCur - sPrev;
                    sPrev = sCur; sCur = sNext;
                }
                acc += 0.3 * Math.sin(v.phase2);
                v.phase2 += inc * 1.004;
                s = acc * 0.6 + 0.01 * v.noise();
                break;
            }
            case 24: { // 가야금: 튕기고 끝을 떠는 농현
                env = Math.min(1, sec / 0.002);
                double bend = 0.5 * Math.exp(-sec / 0.03);
                double nong = 0.45 * Math.sin(TWO_PI * 4.5 * sec) * Math.min(1, Math.max(0, (sec - 0.3) * 2.5));
                inc *= Math.pow(2, (bend + nong) / 12.0);
                double s1 = Math.sin(p), c2 = 2 * Math.cos(p), sPrev = 0, sCur = s1;
                double e = Math.exp(-sec * 3.4), dk = Math.exp(-sec * 1.6);
                s = 0;
                for (int h = 1; h <= 6; h++) {
                    s += sCur * e / h;
                    double sNext = c2 * sCur - sPrev;
                    sPrev = sCur; sCur = sNext;
                    e *= dk;
                }
                s *= 1.1;
                break;
            }
            case 25: { // 대금: 숨소리 섞인 깊은 떨림
                env = Math.min(1, sec / 0.08);
                double scoop = -0.5 * Math.exp(-sec / 0.06);
                double vib = 0.35 * Math.sin(TWO_PI * 4.5 * sec) * Math.min(1, Math.max(0, (sec - 0.35) * 2));
                inc *= Math.pow(2, (scoop + vib) / 12.0);
                double n = v.noise();
                v.lp += 0.15 * (n - v.lp);
                s = Math.sin(p) + 0.2 * Math.sin(2 * p) + 0.08 * Math.sin(3 * p) + 0.5 * v.lp * (0.6 + 0.4 * Math.sin(p));
                s *= 0.8;
                break;
            }
            case 26: { // 해금: 콧소리 나는 찰현
                env = Math.min(1, sec / 0.05);
                double slide = -1.0 * Math.exp(-sec / 0.05);
                double vib = 0.4 * Math.sin(TWO_PI * 5.5 * sec) * Math.min(1, Math.max(0, (sec - 0.15) * 3));
                inc *= Math.pow(2, (slide + vib) / 12.0);
                double raw = saw(p) + 0.03 * v.noise();
                v.lp += 0.3 * (raw - v.lp);
                v.lp2 += 0.04 * (raw - v.lp2);
                s = (v.lp - v.lp2) * 1.8;
                break;
            }
            case 27: { // 오카리나
                env = Math.min(1, sec / 0.03);
                inc *= 1 + 0.004 * Math.sin(TWO_PI * 5 * sec) * Math.min(1, sec * 2);
                s = Math.sin(p) + 0.08 * Math.sin(2 * p) + 0.02 * v.noise();
                break;
            }
            case 28: { // 칼림바
                env = Math.min(1, sec / 0.001);
                s = Math.sin(p) * Math.exp(-sec * 3) + 0.3 * Math.sin(5.4 * p) * Math.exp(-sec * 25);
                break;
            }
            case 29: { // 신스베이스
                env = Math.min(1, sec / 0.003);
                double cut = 0.03 + 0.3 * Math.exp(-sec * 12);
                double raw = 0.5 * sq(p, 0.5) + 0.5 * saw(p);
                v.lp += cut * (raw - v.lp);
                v.lp2 += cut * (v.lp - v.lp2);
                s = v.lp2 * 1.4;
                break;
            }
            case 30: { // 우드베이스
                env = Math.min(1, sec / 0.006) * (0.4 + 0.6 * Math.exp(-sec * 2.5));
                s = Math.sin(p) + 0.5 * Math.sin(2 * p) * Math.exp(-sec * 4) + 0.2 * Math.sin(3 * p) * Math.exp(-sec * 7);
                s *= 0.9;
                break;
            }
            case 7:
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

    private static final double[] METAL = {587, 845, 1199, 1624, 2203, 3312};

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
            case 5: { // 탐
                if (sec > 0.6) return Double.MAX_VALUE;
                double f = 110 + 70 * Math.exp(-sec * 12);
                v.phase += TWO_PI * f / SR;
                s = Math.sin(v.phase) * Math.exp(-sec * 6) * 0.8;
                break;
            }
            case 6:   // 크래시
            case 7: { // 라이드
                boolean crash = v.inst == 6;
                if (sec > (crash ? 1.8 : 1.2)) return Double.MAX_VALUE;
                double n = v.noise();
                double hp = n - v.prevNoise; v.prevNoise = n;
                double hp2 = hp - v.hpPrev; v.hpPrev = hp;
                double metal = 0;
                for (double f : METAL) metal += sq(TWO_PI * f * sec, 0.5);
                metal /= METAL.length;
                v.lp += 0.5 * (metal - v.lp);
                double mHp = metal - v.lp;
                if (crash) s = (hp2 * 0.5 + mHp * 0.25) * Math.exp(-sec * 2.2) * Math.min(1, sec / 0.002) * 0.5;
                else s = (hp2 * 0.15 * Math.exp(-sec * 8) + mHp * 0.25 * Math.exp(-sec * 3.5)) * 0.5;
                break;
            }
            case 8: { // 림샷
                if (sec > 0.08) return Double.MAX_VALUE;
                double n = v.noise();
                double hp = n - v.prevNoise; v.prevNoise = n;
                s = (Math.sin(TWO_PI * 1700 * sec) * 0.6 + Math.sin(TWO_PI * 450 * sec) * 0.4) * Math.exp(-sec * 70)
                        + hp * 0.3 * Math.exp(-sec * 90);
                s *= 0.8;
                break;
            }
            case 9: { // 탬버린
                if (sec > 0.35) return Double.MAX_VALUE;
                double n = v.noise();
                double hp = n - v.prevNoise; v.prevNoise = n;
                double hp2 = hp - v.hpPrev; v.hpPrev = hp;
                s = hp2 * Math.exp(-sec * 11) * (0.6 + 0.4 * Math.sin(TWO_PI * 22 * sec)) * 0.3;
                break;
            }
            case 10: { // 쉐이커
                if (sec > 0.15) return Double.MAX_VALUE;
                double n = v.noise();
                double hp = n - v.prevNoise; v.prevNoise = n;
                s = hp * Math.min(1, sec / 0.012) * Math.exp(-Math.max(0, sec - 0.012) * 35) * 0.22;
                break;
            }
            case 11: { // 카우벨
                if (sec > 0.4) return Double.MAX_VALUE;
                double raw = 0.5 * (sq(TWO_PI * 540 * sec, 0.5) + sq(TWO_PI * 800 * sec, 0.5));
                v.lp += 0.3 * (raw - v.lp);
                s = (raw - v.lp) * Math.exp(-sec * 11) * 0.35;
                break;
            }
            case 12: { // 콩가
                if (sec > 0.4) return Double.MAX_VALUE;
                v.phase += TWO_PI * (300 + 40 * Math.exp(-sec * 40)) / SR;
                s = Math.sin(v.phase) * Math.exp(-sec * 13) * 0.7;
                break;
            }
            case 13: { // 장구 쿵 (궁편)
                if (sec > 0.7) return Double.MAX_VALUE;
                v.phase += TWO_PI * (78 + 30 * Math.exp(-sec * 20)) / SR;
                double n = v.noise();
                v.lp += 0.05 * (n - v.lp);
                s = Math.sin(v.phase) * Math.exp(-sec * 5) * 0.9 + v.lp * Math.exp(-sec * 30) * 1.5;
                break;
            }
            case 14: { // 장구 덕 (채편)
                if (sec > 0.25) return Double.MAX_VALUE;
                double n = v.noise();
                double hp = n - v.prevNoise; v.prevNoise = n;
                v.phase += TWO_PI * (420 + 120 * Math.exp(-sec * 50)) / SR;
                s = Math.sin(v.phase) * Math.exp(-sec * 22) * 0.6 + hp * Math.exp(-sec * 45) * 0.45;
                break;
            }
            default: { // 북
                if (sec > 0.9) return Double.MAX_VALUE;
                v.phase += TWO_PI * (58 + 25 * Math.exp(-sec * 15)) / SR;
                double n = v.noise();
                v.lp += 0.08 * (n - v.lp);
                s = Math.sin(v.phase) * Math.exp(-sec * 4) * 1.1 + v.lp * Math.exp(-sec * 25) * 1.2;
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
