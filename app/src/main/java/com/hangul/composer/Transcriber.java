package com.hangul.composer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 오디오(모노 PCM)에서 음높이를 찾아 음표 목록으로 바꾸는 분석기.
 * YIN 음높이 검출 → 음표 분할 → 템포/조성 추정 → 16분음표 격자로 정리.
 * 노래나 악기 하나로 연주한 멜로디(단선율)에 가장 잘 맞습니다.
 */
public class Transcriber {
    public static final int SR = 16000;
    private static final int WIN = 512;      // 32ms
    private static final int HOP = 320;      // 20ms
    private static final double HOP_SEC = HOP / (double) SR;
    private static final int MIN_TAU = SR / 2000;  // 약 2000Hz (휘파람·높은 악기까지)
    private static final int MAX_TAU = SR / 65;    // 약 65Hz

    public static class Note {
        public double start, dur;
        public int midi;
        public double pitchF;   // 반올림 전 실제 음높이
        Note(double s, double d, int m, double pf) { start = s; dur = d; midi = m; pitchF = pf; }
    }

    public static class Result {
        public final List<Note> notes = new ArrayList<>();
        public double bpm = 110;
        public int key = 0;
        public boolean minor = false;
        public double seconds;
        public double tuningCents;   // 감지된 전체 음정 어긋남 (보정됨)
        public double songStartSec;  // 곡의 첫 스텝이 원본 오디오에서 몇 초인지
    }

    public interface Progress { void update(int percent); }

    /** 선형 보간으로 16kHz로 변환 */
    public static float[] resample(float[] in, int srIn) {
        if (srIn == SR) return in;
        int n = (int) ((long) in.length * SR / srIn);
        float[] out = new float[n];
        double ratio = srIn / (double) SR;
        // 다운샘플 시 간단한 저역 통과 (이동 평균)
        int box = Math.max(1, (int) Math.floor(ratio));
        float[] src = in;
        if (box > 1) {
            src = new float[in.length];
            double acc = 0;
            for (int i = 0; i < in.length; i++) {
                acc += in[i];
                if (i >= box) acc -= in[i - box];
                src[i] = (float) (acc / box);
            }
        }
        for (int i = 0; i < n; i++) {
            double p = i * ratio;
            int i0 = (int) p;
            int i1 = Math.min(src.length - 1, i0 + 1);
            double f = p - i0;
            out[i] = (float) (src[i0] * (1 - f) + src[i1] * f);
        }
        return out;
    }

    public static Result analyze(float[] x, Progress prog) {
        Result res = new Result();
        res.seconds = x.length / (double) SR;
        // 정규화
        float peak = 1e-6f;
        for (float v : x) peak = Math.max(peak, Math.abs(v));
        int frames = Math.max(0, (x.length - WIN - MAX_TAU) / HOP);
        double[] pitch = new double[frames];   // MIDI(실수), 무성음이면 -1
        double[] rms = new double[frames];
        double maxRms = 1e-9;
        for (int f = 0; f < frames; f++) {
            int o = f * HOP;
            double e = 0;
            for (int j = 0; j < WIN; j++) { double v = x[o + j] / peak; e += v * v; }
            rms[f] = Math.sqrt(e / WIN);
            maxRms = Math.max(maxRms, rms[f]);
        }
        double gate = Math.max(0.01, maxRms * 0.06);
        double[] d = new double[MAX_TAU + 2];
        for (int f = 0; f < frames; f++) {
            if (prog != null && (f & 63) == 0) prog.update(f * 80 / Math.max(1, frames));
            pitch[f] = -1;
            if (rms[f] < gate) continue;
            int o = f * HOP;
            // YIN 차분 함수 + 누적 평균 정규화
            double run = 0;
            d[0] = 1;
            int best = -1;
            double bestVal = 1e9;
            for (int tau = 1; tau <= MAX_TAU; tau++) {
                double s = 0;
                for (int j = 0; j < WIN; j++) {
                    double diff = x[o + j] - x[o + j + tau];
                    s += diff * diff;
                }
                run += s;
                d[tau] = run > 0 ? s * tau / run : 1;
            }
            for (int tau = MIN_TAU; tau < MAX_TAU; tau++) {
                if (d[tau] < 0.15) {
                    while (tau + 1 < MAX_TAU && d[tau + 1] < d[tau]) tau++;
                    best = tau;
                    break;
                }
                if (d[tau] < bestVal) { bestVal = d[tau]; best = tau; }
            }
            if (best < 0 || d[best] > 0.35) continue;
            // 포물선 보간
            double t = best;
            if (best > 1 && best < MAX_TAU) {
                double a = d[best - 1], b = d[best], c = d[best + 1];
                double den = a + c - 2 * b;
                if (Math.abs(den) > 1e-12) t = best + 0.5 * (a - c) / den;
            }
            double freq = SR / t;
            pitch[f] = 69 + 12 * Math.log(freq / 440.0) / Math.log(2);
        }
        // 중앙값 필터 (튀는 값 제거)
        double[] sm = new double[frames];
        for (int f = 0; f < frames; f++) {
            if (pitch[f] < 0) { sm[f] = -1; continue; }
            double[] w = new double[5];
            int n = 0;
            for (int k = -2; k <= 2; k++) {
                int i = f + k;
                if (i >= 0 && i < frames && pitch[i] >= 0) w[n++] = pitch[i];
            }
            Arrays.sort(w, 0, n);
            sm[f] = w[n / 2];
        }
        // 전체 음정 보정: 부르는 사람의 기준음이 평균율에서 어긋난 만큼(±50센트 이내) 빼 준다
        double cs = 0, sn = 0, wsum = 0;
        for (int f = 0; f < frames; f++) {
            if (sm[f] < 0) continue;
            double a = 2 * Math.PI * (sm[f] - Math.floor(sm[f]));
            double w = rms[f];
            cs += w * Math.cos(a); sn += w * Math.sin(a); wsum += w;
        }
        if (wsum > 0 && Math.hypot(cs, sn) / wsum > 0.25) {
            double off = Math.atan2(sn, cs) / (2 * Math.PI); // -0.5 ~ 0.5 반음
            res.tuningCents = off * 100;
            for (int f = 0; f < frames; f++) if (sm[f] >= 0) sm[f] -= off;
        }
        if (prog != null) prog.update(85);

        // ----- 음표 분할 -----
        List<Double> cur = new ArrayList<>();
        int start = -1;
        double notePeak = 0;
        for (int f = 0; f < frames; f++) {
            if (sm[f] < 0) {
                closeNote(res, cur, start, f);
                start = -1;
                continue;
            }
            if (start < 0) { start = f; cur.clear(); cur.add(sm[f]); notePeak = rms[f]; continue; }
            double med = median(cur);
            boolean jump = Math.abs(sm[f] - med) > 0.75 && f + 1 < frames && sm[f + 1] >= 0
                    && Math.abs(sm[f + 1] - med) > 0.75;
            // 같은 음 다시 치기: 소리가 뚜렷하게 줄었다가(골) 다시 커질 때만
            boolean reattack = false;
            if (f - start > 4) {
                double dip = Math.min(rms[f - 1], Math.min(rms[f - 2], rms[f - 3]));
                reattack = dip < notePeak * 0.35 && rms[f] > dip * 2.2 && rms[f] > gate * 2;
            }
            if (jump || reattack) {
                closeNote(res, cur, start, f);
                start = f; cur.clear(); cur.add(sm[f]); notePeak = rms[f];
                continue;
            }
            notePeak = Math.max(notePeak, rms[f]);
            cur.add(sm[f]);
        }
        closeNote(res, cur, start, frames);
        // 음이 바뀌는 순간 생기는 옥타브 오검출(짧고 앞뒤와 크게 동떨어진 음) 제거
        for (int i = res.notes.size() - 1; i >= 0; i--) {
            Note n = res.notes.get(i);
            if (n.dur > 0.16) continue;
            Note pv = i > 0 ? res.notes.get(i - 1) : null;
            Note nx = i + 1 < res.notes.size() ? res.notes.get(i + 1) : null;
            boolean farP = pv == null || Math.abs(pv.midi - n.midi) >= 10;
            boolean farN = nx == null || Math.abs(nx.midi - n.midi) >= 10;
            if (farP && farN && (pv != null || nx != null)) {
                res.notes.remove(i);
                if (pv != null && nx != null && pv.midi == nx.midi && nx.start - (pv.start + pv.dur) < 0.3)
                    pv.dur = nx.start - pv.start - 0.02; // 앞뒤 같은 음이면 이어 붙이도록
            }
        }
        // 옥타브 오검출 바로잡기: 앞뒤 음과 동떨어졌는데 한 옥타브 옮기면 자연스럽게 이어지는 음
        for (int i = 0; i < res.notes.size(); i++) {
            Note n = res.notes.get(i);
            int pvM = i > 0 ? res.notes.get(i - 1).midi : -1;
            int nxM = i + 1 < res.notes.size() ? res.notes.get(i + 1).midi : -1;
            if (pvM < 0 && nxM < 0) continue;
            int ref = pvM < 0 ? nxM : nxM < 0 ? pvM : (pvM + nxM) / 2;
            int dv = n.midi - ref;
            if (Math.abs(dv) >= 9) {
                int fixed = n.midi - 12 * (int) Math.round(dv / 12.0);
                boolean okP = pvM < 0 || Math.abs(fixed - pvM) <= 7;
                boolean okN = nxM < 0 || Math.abs(fixed - nxM) <= 7;
                if (okP && okN && fixed != n.midi) {
                    n.pitchF += fixed - n.midi;
                    n.midi = fixed;
                }
            }
        }
        // 음을 미끄러지듯 옮길 때 생기는 짧은 경과음(글라이드)은 바로 붙은 이웃 음에 합치기
        for (int i = res.notes.size() - 1; i >= 0; i--) {
            Note n = res.notes.get(i);
            if (n.dur >= 0.11 || res.notes.size() < 2) continue;
            Note nx = i + 1 < res.notes.size() ? res.notes.get(i + 1) : null;
            Note pv = i > 0 ? res.notes.get(i - 1) : null;
            boolean toNext = nx != null && nx.start - (n.start + n.dur) < 0.03 && Math.abs(nx.midi - n.midi) <= 3;
            boolean toPrev = pv != null && n.start - (pv.start + pv.dur) < 0.03 && Math.abs(pv.midi - n.midi) <= 3;
            if (toNext) { nx.dur += nx.start - n.start; nx.start = n.start; res.notes.remove(i); }
            else if (toPrev) { pv.dur = n.start + n.dur - pv.start; res.notes.remove(i); }
        }
        // 같은 음이 한 프레임 정도 끊긴 것(검출 누락)은 합치기. 틈이 0인 것은 '다시 치기'라 유지
        for (int i = res.notes.size() - 1; i > 0; i--) {
            Note a = res.notes.get(i - 1), b = res.notes.get(i);
            double gap = b.start - (a.start + a.dur);
            if (a.midi == b.midi && gap > 0.005 && gap < 0.025) {
                a.dur = b.start + b.dur - a.start;
                res.notes.remove(i);
            }
        }
        if (prog != null) prog.update(92);
        res.bpm = estimateTempo(res.notes);
        estimateKey(res);
        if (prog != null) prog.update(100);
        return res;
    }

    private static void closeNote(Result res, List<Double> cur, int start, int end) {
        if (start < 0 || end - start < 3 || cur.isEmpty()) return;
        double med = median(cur);
        res.notes.add(new Note(start * HOP_SEC, (end - start) * HOP_SEC, (int) Math.round(med), med));
    }

    private static double median(List<Double> v) {
        if (v.isEmpty()) return 0;
        double[] a = new double[v.size()];
        for (int i = 0; i < a.length; i++) a[i] = v.get(i);
        Arrays.sort(a);
        return a[a.length / 2];
    }

    /** 음표 시작점의 주기성으로 BPM 추정 (60~180) */
    static double estimateTempo(List<Note> notes) {
        if (notes.size() < 4) return 100;
        double res = 0.01;
        double end = 0;
        for (Note n : notes) end = Math.max(end, n.start + n.dur);
        int len = (int) (end / res) + 50;
        double[] env = new double[len];
        for (Note n : notes) {
            int c = (int) Math.round(n.start / res);
            double w = 0.5 + Math.min(1.0, n.dur / 0.5);
            for (int k = -4; k <= 4; k++) {
                int i = c + k;
                if (i >= 0 && i < len) env[i] += w * Math.exp(-k * k / 4.0);
            }
        }
        double bestScore = -1, bestBpm = 100;
        for (double bpm = 60; bpm <= 180; bpm += 0.5) {
            double beat = 60.0 / bpm / res;
            double score = 0;
            // 1박, 2박, 반박 주기의 자기상관을 함께 본다
            double[] mults = {1, 2, 0.5};
            double[] ws = {1.0, 0.5, 0.35};
            for (int m = 0; m < 3; m++) {
                double lag = beat * mults[m];
                int l0 = (int) lag;
                double fr = lag - l0;
                double s = 0;
                for (int i = 0; i + l0 + 1 < len; i++)
                    s += env[i] * (env[i + l0] * (1 - fr) + env[i + l0 + 1] * fr);
                score += ws[m] * s;
            }
            double lg = Math.log(bpm / 110.0) / Math.log(2);
            score *= Math.exp(-lg * lg / (2 * 0.6 * 0.6)); // 110 BPM 근처 선호
            if (score > bestScore) { bestScore = score; bestBpm = bpm; }
        }
        return Math.round(bestBpm);
    }

    private static final double[] MAJOR_PROFILE = {6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88};
    private static final double[] MINOR_PROFILE = {6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17};

    static void estimateKey(Result r) {
        double[] h = new double[12];
        for (Note n : r.notes) h[((n.midi % 12) + 12) % 12] += n.dur;
        double best = -2;
        for (int k = 0; k < 12; k++)
            for (int mi = 0; mi < 2; mi++) {
                double[] p = mi == 0 ? MAJOR_PROFILE : MINOR_PROFILE;
                double[] rot = new double[12];
                for (int i = 0; i < 12; i++) rot[i] = p[((i - k) % 12 + 12) % 12];
                double c = corr(h, rot);
                if (c > best) { best = c; r.key = k; r.minor = mi == 1; }
            }
    }

    private static double corr(double[] a, double[] b) {
        double ma = 0, mb = 0;
        for (int i = 0; i < 12; i++) { ma += a[i]; mb += b[i]; }
        ma /= 12; mb /= 12;
        double num = 0, da = 0, db = 0;
        for (int i = 0; i < 12; i++) {
            num += (a[i] - ma) * (b[i] - mb);
            da += (a[i] - ma) * (a[i] - ma);
            db += (b[i] - mb) * (b[i] - mb);
        }
        return da * db > 0 ? num / Math.sqrt(da * db) : 0;
    }

    /**
     * 분석 결과를 곡에 적용. 반환값: 실제로 들어간 음표 수.
     * 멜로디 음역(도4~도6)에 맞게 옥타브를 옮기고 16분음표 격자에 맞춘다.
     */
    public static int applyToSong(Song s, Result r, int bpm, boolean accompany) {
        return applyToSong(s, r, bpm, accompany, false);
    }

    private static final int[] MAJOR_SC = {0, 2, 4, 5, 7, 9, 11};
    private static final int[] MINOR_SC = {0, 2, 3, 5, 7, 8, 10, 11}; // 이끔음(시) 포함

    /** 음계 밖 음을 실제 음높이에 더 가까운 음계 음으로 옮김 */
    static int snap(int midi, double pf, int key, boolean minor) {
        int[] sc = minor ? MINOR_SC : MAJOR_SC;
        if (inScale(midi, key, sc)) return midi;
        int up = midi + 1, down = midi - 1;
        boolean u = inScale(up, key, sc), d = inScale(down, key, sc);
        if (u && d) return (pf >= midi) ? up : down;
        return u ? up : d ? down : midi;
    }

    private static boolean inScale(int midi, int key, int[] sc) {
        int rel = ((midi - key) % 12 + 12) % 12;
        for (int v : sc) if (v == rel) return true;
        return false;
    }

    public static int applyToSong(Song s, Result r, int bpm, boolean accompany, boolean snapScale) {
        for (Song.Track t : s.tracks) t.clear();
        s.bpm = bpm;
        Song.Track m = s.tracks[Song.MELODY];
        if (r.notes.isEmpty()) return 0;
        double stepSec = 60.0 / bpm / 4.0;
        double beatSec = stepSec * 4;

        // 박자 위상: 음표 시작점이 박에 가장 잘 맞는 오프셋
        double re = 0, im = 0;
        for (Note n : r.notes) {
            double a = 2 * Math.PI * n.start / beatSec;
            double w = Math.min(1.0, n.dur / 0.3);
            re += w * Math.cos(a); im += w * Math.sin(a);
        }
        double phase = Math.atan2(im, re) / (2 * Math.PI) * beatSec;
        if (phase < 0) phase += beatSec;
        double first = r.notes.get(0).start;
        while (phase > first + stepSec * 0.5) phase -= beatSec;
        int firstStep = (int) Math.round((first - phase) / stepSec);
        int barShift = (firstStep / 16) * 16;
        r.songStartSec = phase + barShift * stepSec;

        // 옥타브 맞추기: 음높이 중앙값이 멜로디 음역 가운데(솔4~레5)로
        int[] ps = new int[r.notes.size()];
        for (int i = 0; i < ps.length; i++) {
            Note n = r.notes.get(i);
            ps[i] = snapScale ? snap(n.midi, n.pitchF, r.key, r.minor) : n.midi;
        }
        int[] sorted = ps.clone();
        Arrays.sort(sorted);
        int med = sorted[sorted.length / 2];
        int center = m.baseNote + m.rows / 2; // 72
        int lo = m.baseNote, hi = m.baseNote + m.rows - 1;
        // 음역 안에 가장 많은 음이 들어가는 옥타브 이동 (같으면 덜 옮기는 쪽, 그다음 가운데에 가까운 쪽)
        int shift = 0;
        double bestFit = -1e9;
        for (int k = -4; k <= 4; k++) {
            int in = 0;
            for (int p : ps) if (p + 12 * k >= lo && p + 12 * k <= hi) in++;
            double fit = in * 10 - Math.abs(k) * 0.5 - Math.abs(med + 12 * k - center) * 0.01;
            if (fit > bestFit) { bestFit = fit; shift = 12 * k; }
        }

        int maxStep = Song.MAX_STEPS;
        int lastEnd = 0, count = 0;
        for (int ni = 0; ni < r.notes.size(); ni++) {
            Note n = r.notes.get(ni);
            int st = (int) Math.round((n.start - phase) / stepSec) - barShift;
            int en = (int) Math.round((n.start + n.dur - phase) / stepSec) - barShift;
            if (st < 0) st = 0;
            if (en <= st) en = st + 1;
            if (st >= maxStep) break;
            int p = ps[ni] + shift;
            while (p < lo) p += 12;
            while (p > hi) p -= 12;
            int row = m.rowOfPitch(p);
            // 앞 음표와 겹치면 앞 음표를 이 음 시작점까지 줄임 (단선율 유지)
            for (int rr = 0; rr < m.rows; rr++) {
                int c = m.findNote(rr, st);
                if (c >= 0 && c < st) m.len[rr][c] = st - c;
                else if (c == st) m.len[rr][c] = 0;
            }
            m.addNote(row, st, en - st, maxStep);
            lastEnd = Math.max(lastEnd, Math.min(en, maxStep));
            count++;
        }
        s.bars = Math.max(1, Math.min(Song.MAX_BARS, (lastEnd + 15) / 16));
        // 마디 밖 정리
        int limit = s.steps();
        for (int rr = 0; rr < m.rows; rr++)
            for (int st = 0; st < Song.MAX_STEPS; st++) {
                if (st >= limit) m.len[rr][st] = 0;
                else if (m.len[rr][st] > 0 && st + m.len[rr][st] > limit) m.len[rr][st] = limit - st;
            }
        m.instrument = 0;
        if (accompany) AutoComposer.accompany(s, r.key, r.minor);
        return count;
    }
}
