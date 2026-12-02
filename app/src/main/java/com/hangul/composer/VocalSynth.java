package com.hangul.composer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 노래 합성: TTS가 읽은 음절 소리를 멜로디의 음높이·길이에 맞게 바꿔 이어 붙인다.
 * - 음높이 분석(YIN) → 피치마크 → TD-PSOLA로 음높이 변경 + 모음 부분만 늘리기
 * - 첫 자음(ㅅ, ㅎ 등 무성음)은 그대로 두고 박자보다 살짝 앞에 배치해 모음이 박에 맞도록 함
 */
public class VocalSynth {
    public static final int SR = Synth.SR;

    /** 분석된 음절 */
    public static class Unit {
        public float[] x;        // 44.1kHz
        public int voiceStart;   // 유성음(모음) 시작
        public int voiceEnd;     // 유성음 끝
        public int[] marks;      // 피치마크 위치
        public int[] periods;    // 각 마크의 주기(샘플)
        public boolean voiced;
    }

    // ---------------- 가사 나누기 ----------------

    /** 가사를 음절 목록으로: 한글은 글자 하나가 한 음절, 영어/숫자는 단어 하나가 한 음절. "-"는 앞 음절 늘이기. */
    public static List<String> splitLyrics(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        StringBuilder word = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean hangul = c >= 0xAC00 && c <= 0xD7A3;
            boolean latin = Character.isLetterOrDigit(c) && !hangul;
            if (latin) { word.append(c); continue; }
            if (word.length() > 0) { out.add(word.toString()); word.setLength(0); }
            if (hangul) out.add(String.valueOf(c));
            else if (c == '-' || c == '~') out.add("-");
        }
        if (word.length() > 0) out.add(word.toString());
        return out;
    }

    /** 노래할 음표 목록: 시작 스텝 순서로, 같은 시점에 여러 음이면 가장 높은 음. {시작, 길이, 음높이} */
    public static List<int[]> vocalNotes(Song s) {
        Song.Track m = s.tracks[Song.MELODY];
        List<int[]> out = new ArrayList<>();
        for (int st = 0; st < s.steps(); st++) {
            for (int r = 0; r < m.rows; r++) { // row 0 = 가장 높은 음
                int l = m.len[r][st];
                if (l > 0) { out.add(new int[]{st, Math.min(l, s.steps() - st), m.pitchOfRow(r)}); break; }
            }
        }
        return out;
    }

    // ---------------- 음절 분석 ----------------

    public static Unit analyze(float[] pcm, int sr) {
        float[] x = resample(pcm, sr, SR);
        // 앞뒤 무음 자르기
        float peak = 1e-6f;
        for (float v : x) peak = Math.max(peak, Math.abs(v));
        for (int i = 0; i < x.length; i++) x[i] /= peak;
        int win = 441;
        double thr = 0.02;
        int s0 = 0, s1 = x.length;
        while (s0 + win < x.length && rms(x, s0, win) < thr) s0 += win / 4;
        while (s1 - win > s0 && rms(x, s1 - win, win) < thr) s1 -= win / 4;
        float[] y = new float[Math.max(1, s1 - s0)];
        System.arraycopy(x, s0, y, 0, y.length);
        Unit u = new Unit();
        u.x = y;

        // 음높이 분석: 11025Hz로 줄여서 5ms 간격 YIN
        int dec = 4, srd = SR / dec;
        float[] d = new float[y.length / dec];
        for (int i = 0; i < d.length; i++) {
            float acc = 0;
            for (int k = 0; k < dec; k++) acc += y[i * dec + k];
            d[i] = acc / dec;
        }
        int W = 256, hop = 55, minTau = srd / 700, maxTau = srd / 65;
        int frames = Math.max(0, (d.length - W - maxTau) / hop);
        double[] period = new double[frames]; // 44.1kHz 샘플 단위, 무성음이면 0
        double[] cm = new double[maxTau + 2];
        for (int f = 0; f < frames; f++) {
            int o = f * hop;
            double e = 0;
            for (int j = 0; j < W; j++) e += d[o + j] * d[o + j];
            if (Math.sqrt(e / W) < 0.03) continue;
            double run = 0;
            cm[0] = 1;
            for (int tau = 1; tau <= maxTau; tau++) {
                double s = 0;
                for (int j = 0; j < W; j++) { double df = d[o + j] - d[o + j + tau]; s += df * df; }
                run += s;
                cm[tau] = run > 0 ? s * tau / run : 1;
            }
            int best = -1;
            for (int tau = minTau; tau < maxTau; tau++) {
                if (cm[tau] < 0.2) {
                    while (tau + 1 < maxTau && cm[tau + 1] < cm[tau]) tau++;
                    best = tau;
                    break;
                }
            }
            if (best > 0) period[f] = best * dec;
        }
        // 가장 긴 유성 구간 찾기 (짧은 끊김은 메움)
        int bestS = -1, bestE = -1, cs = -1, gap = 0;
        for (int f = 0; f <= frames; f++) {
            boolean v = f < frames && period[f] > 0;
            if (v) {
                if (cs < 0) cs = f;
                gap = 0;
            } else if (cs >= 0) {
                gap++;
                if (gap > 3 || f == frames) {
                    int ce = f - gap + 1;
                    if (ce - cs > bestE - bestS) { bestS = cs; bestE = ce; }
                    cs = -1; gap = 0;
                }
            }
        }
        if (bestS < 0 || bestE - bestS < 4) { u.voiced = false; u.voiceStart = 0; u.voiceEnd = y.length; return u; }
        // 끊긴 프레임 보간
        double lastP = 0;
        for (int f = bestS; f < bestE; f++) {
            if (period[f] > 0) lastP = period[f]; else period[f] = lastP;
        }
        u.voiced = true;
        u.voiceStart = Math.min(y.length - 1, bestS * hop * dec);
        u.voiceEnd = Math.min(y.length, (bestE - 1) * hop * dec + W * dec);

        // 피치마크: 주기마다, 근처 최대값에 맞춤
        List<int[]> mk = new ArrayList<>();
        double pos = u.voiceStart;
        // 첫 마크는 첫 주기 안의 최대값
        int p0 = (int) periodAt(period, bestS, bestE, u.voiceStart, hop * dec);
        int first = argmax(y, u.voiceStart, Math.min(y.length, u.voiceStart + p0));
        pos = first;
        while (pos < u.voiceEnd) {
            int per = (int) Math.round(periodAt(period, bestS, bestE, (int) pos, hop * dec));
            if (per < 20) per = 20;
            mk.add(new int[]{(int) pos, per});
            int c = (int) pos + per;
            int r = per / 5;
            int nx = argmax(y, Math.max(0, c - r), Math.min(y.length, c + r + 1));
            if (nx <= pos) nx = c;
            pos = nx;
        }
        u.marks = new int[mk.size()];
        u.periods = new int[mk.size()];
        for (int i = 0; i < mk.size(); i++) { u.marks[i] = mk.get(i)[0]; u.periods[i] = mk.get(i)[1]; }
        if (u.marks.length < 3) u.voiced = false;
        return u;
    }

    private static double periodAt(double[] period, int fs, int fe, int sample, int hopSamples) {
        int f = Math.max(fs, Math.min(fe - 1, sample / hopSamples));
        return period[f] > 0 ? period[f] : 200;
    }

    private static int argmax(float[] y, int a, int b) {
        int best = a;
        float bv = -1e9f;
        for (int i = a; i < b; i++) if (y[i] > bv) { bv = y[i]; best = i; }
        return best;
    }

    private static double rms(float[] x, int o, int n) {
        double e = 0;
        for (int i = 0; i < n; i++) e += x[o + i] * x[o + i];
        return Math.sqrt(e / n);
    }

    static float[] resample(float[] in, int srIn, int srOut) {
        if (srIn == srOut) return in.clone();
        int n = (int) ((long) in.length * srOut / srIn);
        float[] out = new float[n];
        double ratio = srIn / (double) srOut;
        for (int i = 0; i < n; i++) {
            double p = i * ratio;
            int i0 = (int) p;
            int i1 = Math.min(in.length - 1, i0 + 1);
            double f = p - i0;
            out[i] = (float) (in[i0] * (1 - f) + in[i1] * f);
        }
        return out;
    }

    // ---------------- 노래 렌더링 ----------------

    /**
     * 곡 전체 보컬을 44.1kHz로 만든다. 길이 = 곡 길이 + 1초.
     * bank: 음절 → 분석 결과. octave: 음높이 옥타브 이동 (-1, 0, +1)
     */
    public static float[] render(Song s, List<String> syllables, Map<String, Unit> bank, int octave, String fallback) {
        double stepSec = 60.0 / s.bpm / 4.0;
        int total = (int) (s.steps() * stepSec * SR) + SR;
        float[] out = new float[total];
        List<int[]> notes = vocalNotes(s);
        String prevSyl = null;
        Unit prevUnit = null;
        double prevPitch = -1;
        double prevEnd = -1;
        int si = 0;
        for (int ni = 0; ni < notes.size(); ni++) {
            int[] n = notes.get(ni);
            String syl = si < syllables.size() ? syllables.get(si) : fallback;
            si++;
            boolean hold = "-".equals(syl);
            if (hold) syl = prevSyl;
            Unit u = syl == null ? null : bank.get(syl);
            double start = n[0] * stepSec;
            double dur = n[1] * stepSec;
            double pitch = n[2] + 12 * octave;
            // 다음 음과 붙어 있으면 숨쉬는 틈을 조금만
            double nextStart = ni + 1 < notes.size() ? notes.get(ni + 1)[0] * stepSec : 1e9;
            double singDur = Math.min(dur, nextStart - start) - 0.03;
            if (singDur < 0.06) singDur = 0.06;
            boolean legato = prevEnd >= 0 && start - prevEnd < 0.08;
            if (u != null) {
                singNote(out, u, start, singDur, pitch, legato ? prevPitch : -1, hold);
            }
            prevSyl = syl;
            prevUnit = u;
            prevPitch = pitch;
            prevEnd = start + singDur;
        }
        return out;
    }

    /** 음절 하나를 지정한 음높이·길이로 불러 out에 더한다 */
    static void singNote(float[] out, Unit u, double startSec, double durSec, double midi,
                         double fromMidi, boolean holdVowel) {
        float[] x = u.x;
        int outStart = (int) (startSec * SR);
        if (!u.voiced) {
            // 무성음뿐인 음절: 그대로 (길이만 자름)
            int n = Math.min(x.length, (int) (durSec * SR));
            for (int i = 0; i < n; i++) {
                int o = outStart + i;
                if (o >= 0 && o < out.length) out[o] += x[i] * fade(i, n, 200, 600) * 0.5f;
            }
            return;
        }
        // 1) 첫 자음: 모음이 박에 맞도록 앞에 배치 (최대 0.12초), 이어 부르기(-)면 생략
        int cons = holdVowel ? 0 : Math.min(u.voiceStart, (int) (0.12 * SR));
        int consFrom = u.voiceStart - cons;
        if (outStart - cons < 0) { // 곡 맨 앞: 모음을 최대 0.04초 늦추고, 그래도 넘치면 자음 앞부분을 줄임
            int over = cons - outStart;
            int late = Math.min(over, (int) (0.04 * SR));
            outStart += late;
            durSec = Math.max(0.05, durSec - late / (double) SR);
            int trim = over - late;
            consFrom += trim;
            cons -= trim;
        }
        for (int i = 0; i < cons; i++) {
            int o = outStart - cons + i;
            if (o >= 0 && o < out.length) out[o] += x[consFrom + i] * fade(i, cons + 1000, 120, 0);
        }
        // 2) 유성음 구간 PSOLA
        int[] marks = u.marks, per = u.periods;
        int srcA = marks[0], srcB = marks[marks.length - 1];
        double srcLen = Math.max(1, srcB - srcA);
        int outLen = (int) (durSec * SR);
        if (outLen < 100) return;
        // 시간 대응: 앞 전이부(head)와 끝 받침(tail)은 원래 속도, 가운데 모음만 늘리기
        double head = holdVowel ? 0 : Math.min(0.06 * SR, srcLen * 0.25);
        double tail = Math.min(0.07 * SR, srcLen * 0.25);
        double mid = srcLen - head - tail;
        double outMid = outLen - head - tail;
        boolean piecewise = outMid > 0.02 * SR && mid > 0;
        if (holdVowel) { // 앞 음절 모음을 이어 부를 때는 모음 가운데부터
            srcA = marks[marks.length / 3];
            srcLen = Math.max(1, srcB - srcA);
            mid = srcLen - tail;
            outMid = outLen - tail;
            piecewise = outMid > 0 && mid > 0;
        }

        float[] acc = new float[outLen + 4000];
        float[] wsum = new float[outLen + 4000];
        double t = 0;
        int lastMark = 0;
        while (t < outLen) {
            double ts = t / SR;
            // 목표 음높이: 앞 음에서 미끄러지듯(포르타멘토) + 길게 끌면 비브라토
            double m = midi;
            if (fromMidi > 0) m += (fromMidi - midi) * Math.exp(-ts / 0.035);
            double vibAmt = Math.min(1, Math.max(0, (ts - 0.25) / 0.3));
            m += 0.28 * vibAmt * Math.sin(2 * Math.PI * 5.4 * ts);
            double f0 = 440 * Math.pow(2, (m - 69) / 12.0);
            double tOut = SR / f0;
            // 원본 위치 대응
            double src;
            if (piecewise) {
                double h = holdVowel ? 0 : head;
                if (t < h) src = srcA + t;
                else if (t < h + outMid) src = srcA + h + (t - h) * (mid / outMid);
                else src = srcA + h + mid + (t - h - outMid);
            } else src = srcA + t * (srcLen / outLen);
            // 모음이 아주 길면 원본 모음 가운데를 왕복(루프)하는 대신 위 대응이 늘려 줌
            int k = nearestMark(marks, (int) src, lastMark);
            lastMark = k;
            int c = marks[k], p = per[k];
            // 창 길이: 원본 2주기. 음을 많이 올릴 때는 목표 주기에 맞춰 줄여야 음높이가 또렷함
            int half = (int) Math.max(16, Math.min(p, Math.round(tOut)));
            int oc = (int) Math.round(t);
            for (int j = -half; j <= half; j++) {
                int si = c + j;
                int oi = oc + j;
                if (si < 0 || si >= x.length || oi < 0 || oi >= acc.length) continue;
                float w = (float) (0.5 + 0.5 * Math.cos(Math.PI * j / half));
                acc[oi] += x[si] * w;
                wsum[oi] += w;
            }
            t += tOut;
        }
        // 정규화 + 앞뒤 페이드 + 출력
        for (int i = 0; i < outLen; i++) {
            float v = acc[i] / Math.max(0.6f, wsum[i]);
            v *= fade(i, outLen, holdVowel ? 400 : 60, 900);
            int o = outStart + i;
            if (o >= 0 && o < out.length) out[o] += v;
        }
    }

    private static int nearestMark(int[] marks, int pos, int from) {
        int k = Math.max(0, Math.min(marks.length - 1, from));
        while (k + 1 < marks.length && Math.abs(marks[k + 1] - pos) <= Math.abs(marks[k] - pos)) k++;
        while (k > 0 && Math.abs(marks[k - 1] - pos) < Math.abs(marks[k] - pos)) k--;
        return k;
    }

    private static float fade(int i, int n, int in, int out) {
        float a = in > 0 ? Math.min(1f, i / (float) in) : 1f;
        float b = out > 0 ? Math.min(1f, (n - i) / (float) out) : 1f;
        return Math.max(0, Math.min(a, b));
    }
}
