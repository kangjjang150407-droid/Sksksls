package com.hangul.composer;

import java.util.Random;

/** 코드 진행을 바탕으로 멜로디·베이스·드럼을 자동으로 만들어 주는 간단한 작곡 도우미. */
public class AutoComposer {
    private static final int[] MAJOR = {0, 2, 4, 5, 7, 9, 11};
    private static final int[] MINOR = {0, 2, 3, 5, 7, 8, 10};
    private static final int[][] PROGS = {
            {0, 4, 5, 3},  // I - V - vi - IV
            {5, 3, 0, 4},  // vi - IV - I - V
            {0, 5, 3, 4},  // I - vi - IV - V
            {3, 4, 2, 5},  // IV - V - iii - vi (한국 발라드풍)
            {0, 3, 4, 0},  // I - IV - V - I
            {1, 4, 0, 5},  // ii - V - I - vi
    };
    private static final String[] PROG_NAMES = {
            "I-V-vi-IV", "vi-IV-I-V", "I-vi-IV-V", "IV-V-iii-vi", "I-IV-V-I", "ii-V-I-vi"};
    private static final String[] KEY_NAMES = {"다", "올림다", "라", "내림마", "마", "바", "올림바", "사", "내림가", "가", "내림나", "나"};
    private static final int[][] RHYTHMS = {
            {4, 4, 4, 4}, {2, 2, 4, 2, 2, 4}, {4, 2, 2, 8}, {2, 2, 2, 2, 4, 4},
            {6, 2, 4, 4}, {3, 3, 2, 4, 4}, {4, 4, 8}, {2, 2, 2, 2, 2, 2, 4}, {8, 4, 4}
    };

    /** 반환값: 사용자에게 보여 줄 설명 */
    public static String compose(Song s, Random r, boolean minor) {
        for (Song.Track t : s.tracks) t.clear();
        int[] scale = minor ? MINOR : MAJOR;
        int[] keys = {0, 2, 5, 7, 9};
        int key = keys[r.nextInt(keys.length)];
        int pi = r.nextInt(PROGS.length);
        int[] prog = PROGS[pi];
        s.bpm = 84 + r.nextInt(9) * 6;
        int steps = s.steps();

        addDrums(s, r);
        int[] degs = new int[s.bars];
        for (int b = 0; b < s.bars; b++) degs[b] = prog[b % 4];
        addBass(s, key, scale, degs, r.nextInt(3));
        Song.Track bass = s.tracks[Song.BASS];

        // ----- 멜로디 -----
        Song.Track m = s.tracks[Song.MELODY];
        int lo = 60, hi = 84; // 자동작곡 멜로디 음역: 도4 ~ 도6
        // 음계 음 목록
        int[] pool = new int[64];
        int pc = 0;
        for (int pitch = lo; pitch <= hi; pitch++) {
            int rel = ((pitch - key) % 12 + 12) % 12;
            for (int sd : scale) if (sd == rel) { pool[pc++] = pitch; break; }
        }
        int idx = pc / 2;
        int[] motif = RHYTHMS[r.nextInt(RHYTHMS.length)];
        for (int b = 0; b < s.bars; b++) {
            int deg = prog[b % 4];
            int[] rhythm = (b % 2 == 0) ? motif : RHYTHMS[r.nextInt(RHYTHMS.length)];
            boolean last = b == s.bars - 1;
            if (last) rhythm = new int[]{4, 4, 8};
            int pos = 0;
            for (int ni = 0; ni < rhythm.length; ni++) {
                int len = rhythm[ni];
                int step = b * 16 + pos;
                pos += len;
                if (!last && ni > 0 && r.nextInt(8) == 0) continue; // 쉼표
                int move = r.nextInt(7) - 3;
                if (Math.abs(move) == 3 && r.nextBoolean()) move /= 3;
                idx = Math.max(1, Math.min(pc - 2, idx + move));
                if ((step % 8) == 0 || last) idx = nearestChordTone(pool, pc, idx, key, scale, deg);
                if (last && ni == rhythm.length - 1) idx = nearestChordTone(pool, pc, idx, key, scale, 0);
                m.addNote(m.rowOfPitch(pool[idx]), step, len, steps);
            }
        }
        int[] insts = {0, 1, 3, 4, 5, 6, 7};
        m.instrument = insts[r.nextInt(insts.length)];
        bass.instrument = r.nextBoolean() ? 1 : 3;
        fillExtraTracks(s, key, minor, degs);
        return KEY_NAMES[key] + (minor ? "단조" : "장조") + " · 코드 " + PROG_NAMES[pi] + " · BPM " + s.bpm;
    }

    static void addDrums(Song s, Random r) {
        int steps = s.steps();
        Song.Track d = s.tracks[Song.DRUM];
        boolean busy = r.nextBoolean();
        for (int b = 0; b < s.bars; b++) {
            int o = b * 16;
            d.addNote(0, o, 1, steps);
            d.addNote(0, o + 8, 1, steps);
            if (busy) d.addNote(0, o + 10, 1, steps);
            if (r.nextInt(3) == 0) d.addNote(0, o + 6, 1, steps);
            d.addNote(1, o + 4, 1, steps);
            d.addNote(1, o + 12, 1, steps);
            for (int k = 0; k < 16; k += 2) d.addNote(3, o + k, 1, steps);
            if (b % 4 == 3) { d.addNote(4, o + 14, 1, steps); d.len[3][o + 14] = 0; d.addNote(2, o + 12, 1, steps); }
            if (b % 4 == 3 && busy) { d.addNote(5, o + 13, 1, steps); d.addNote(5, o + 15, 1, steps); }
        }
    }

    static void addBass(Song s, int key, int[] scale, int[] degs, int bp) {
        int steps = s.steps();
        Song.Track bass = s.tracks[Song.BASS];
        for (int b = 0; b < s.bars; b++) {
            int deg = degs[b];
            int root = bassPitch(bass, key + scale[deg]);
            int fifth = bassPitch(bass, key + scale[(deg + 4) % 7]);
            int o = b * 16;
            if (bp == 0) {
                for (int k = 0; k < 16; k += 4) bass.addNote(bass.rowOfPitch(root), o + k, 3, steps);
            } else if (bp == 1) {
                bass.addNote(bass.rowOfPitch(root), o, 6, steps);
                bass.addNote(bass.rowOfPitch(root), o + 6, 2, steps);
                bass.addNote(bass.rowOfPitch(fifth), o + 8, 4, steps);
                bass.addNote(bass.rowOfPitch(root), o + 12, 4, steps);
            } else {
                for (int k = 0; k < 16; k += 2)
                    bass.addNote(bass.rowOfPitch(k == 12 ? fifth : root), o + k, 2, steps);
            }
        }
    }

    /** 멜로디에 어울리는 코드를 마디마다 고른다 (음계 도수 0~6) */
    public static int[] chooseChords(Song s, int key, boolean minor) {
        int[] scale = minor ? MINOR : MAJOR;
        Song.Track m = s.tracks[Song.MELODY];
        int[] cands = minor ? new int[]{0, 2, 3, 4, 5, 6} : new int[]{0, 1, 2, 3, 4, 5};
        int[] degs = new int[s.bars];
        int prev = 0;
        for (int b = 0; b < s.bars; b++) {
            double[] w = new double[12];
            for (int row = 0; row < m.rows; row++)
                for (int st = 0; st < s.steps(); st++) {
                    int l = m.len[row][st];
                    if (l <= 0) continue;
                    int a = Math.max(st, b * 16), e = Math.min(st + l, b * 16 + 16);
                    if (e <= a) continue;
                    double wt = e - a;
                    if (st >= b * 16 && (st % 4) == 0) wt *= 1.5;
                    w[m.pitchOfRow(row) % 12] += wt;
                }
            int best = 0;
            double bestScore = -1e9;
            for (int deg : cands) {
                int[] tones = {scale[deg], scale[(deg + 2) % 7], scale[(deg + 4) % 7]};
                double sc = 0;
                for (int pc = 0; pc < 12; pc++) {
                    if (w[pc] == 0) continue;
                    int rel = ((pc - key) % 12 + 12) % 12;
                    boolean tone = rel == tones[0] || rel == tones[1] || rel == tones[2];
                    sc += tone ? w[pc] : -0.4 * w[pc];
                    if (rel == tones[0]) sc += 0.3 * w[pc];
                }
                if (deg == 0) sc += 0.8;
                if (deg == 0 && (b == 0 || b == s.bars - 1)) sc += 3;
                if (deg == prev) sc -= 0.5;
                if (sc > bestScore) { bestScore = sc; best = deg; }
            }
            degs[b] = best;
            prev = best;
        }
        return degs;
    }

    private static final double[] MAJOR_PROFILE = {6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88};
    private static final double[] MINOR_PROFILE = {6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17};

    /** 멜로디(없으면 베이스)로 조성 추정. 반환 {조 0~11, 단조면 1} */
    public static int[] detectKey(Song s) {
        double[] h = new double[12];
        for (int ti : new int[]{Song.MELODY, Song.BASS}) {
            Song.Track t = s.tracks[ti];
            for (int r = 0; r < t.rows; r++)
                for (int st = 0; st < s.steps(); st++)
                    if (t.len[r][st] > 0) h[t.pitchOfRow(r) % 12] += t.len[r][st] * (ti == Song.MELODY ? 1 : 0.5);
        }
        int bestK = 0, bestM = 0;
        double best = -2;
        for (int k = 0; k < 12; k++)
            for (int mi = 0; mi < 2; mi++) {
                double[] p = mi == 0 ? MAJOR_PROFILE : MINOR_PROFILE;
                double ma = 0, mb = 0;
                for (int i = 0; i < 12; i++) { ma += h[i]; mb += p[((i - k) % 12 + 12) % 12]; }
                ma /= 12; mb /= 12;
                double num = 0, da = 0, db = 0;
                for (int i = 0; i < 12; i++) {
                    double x = h[i] - ma, y = p[((i - k) % 12 + 12) % 12] - mb;
                    num += x * y; da += x * x; db += y * y;
                }
                double c = da * db > 0 ? num / Math.sqrt(da * db) : 0;
                if (c > best + 1e-9 || (Math.abs(c - best) < 1e-9 && mi == 0)) { best = c; bestK = k; bestM = mi; }
            }
        return new int[]{bestK, bestM};
    }

    /** 이미 있는 멜로디에 어울리는 코드를 마디마다 골라 베이스·드럼 반주를 만든다. 반환: 코드 이름 목록 */
    public static String accompany(Song s, int key, boolean minor) {
        Random r = new Random();
        int[] scale = minor ? MINOR : MAJOR;
        s.tracks[Song.BASS].clear();
        s.tracks[Song.DRUM].clear();
        int[] degs = chooseChords(s, key, minor);
        StringBuilder names = new StringBuilder();
        for (int b = 0; b < Math.min(8, s.bars); b++)
            names.append(b == 0 ? "" : "-").append(chordName(key + scale[degs[b]], minor, degs[b]));
        addDrums(s, r);
        addBass(s, key, scale, degs, 1);
        s.tracks[Song.BASS].instrument = 1;
        fillExtraTracks(s, key, minor, degs);
        return KEY_NAMES[key] + (minor ? "단조" : "장조") + " · " + names + (s.bars > 8 ? "…" : "");
    }

    // ---------------- 추가 트랙 자동 채우기 ----------------

    /** 자동 채우기 방식이 정해진 추가 트랙(4번째부터)을 모두 다시 채운다 */
    public static void fillExtraTracks(Song s) {
        boolean any = false;
        for (int i = Song.BASE_TRACKS; i < s.tracks.length; i++) if (s.tracks[i].fill != Song.FILL_NONE) any = true;
        if (!any) return;
        int[] k = detectKey(s);
        fillExtraTracks(s, k[0], k[1] == 1, chooseChords(s, k[0], k[1] == 1));
    }

    static void fillExtraTracks(Song s, int key, boolean minor, int[] degs) {
        for (int i = Song.BASE_TRACKS; i < s.tracks.length; i++)
            if (s.tracks[i].fill != Song.FILL_NONE) fillTrack(s, i, key, minor, degs);
    }

    /** 트랙 하나를 정해진 방식으로 채운다 (조성·코드는 멜로디에서 추정) */
    public static void fillTrack(Song s, int idx) {
        int[] k = detectKey(s);
        fillTrack(s, idx, k[0], k[1] == 1, chooseChords(s, k[0], k[1] == 1));
    }

    static void fillTrack(Song s, int idx, int key, boolean minor, int[] degs) {
        Song.Track t = s.tracks[idx];
        t.clear();
        int steps = s.steps();
        int[] scale = minor ? MINOR : MAJOR;
        if (t.type == Song.DRUM) {
            for (int b = 0; b < s.bars; b++) {
                int o = b * 16;
                if (t.fill == Song.FILL_JANGGU) {
                    // 장구: 덩(쿵+덕) . . 덕 . . 쿵 . 덕 . 덕 . 쿵 . 덕 .
                    t.addNote(13, o, 1, steps); t.addNote(14, o, 1, steps);
                    t.addNote(14, o + 3, 1, steps);
                    t.addNote(13, o + 6, 1, steps);
                    t.addNote(14, o + 8, 1, steps);
                    t.addNote(14, o + 10, 1, steps);
                    t.addNote(13, o + 12, 1, steps);
                    t.addNote(14, o + 14, 1, steps);
                    if (b % 4 == 3) { t.addNote(15, o + 12, 1, steps); t.addNote(13, o + 15, 1, steps); }
                } else { // 퍼커션: 쉐이커 16분, 탬버린 2·4박, 콩가, 마디 첫 박 크래시(4마디마다)
                    for (int k = 0; k < 16; k++) t.addNote(10, o + k, 1, steps);
                    t.addNote(9, o + 4, 1, steps);
                    t.addNote(9, o + 12, 1, steps);
                    t.addNote(12, o + 3, 1, steps);
                    t.addNote(12, o + 10, 1, steps);
                    t.addNote(12, o + 11, 1, steps);
                    if (b % 4 == 0) t.addNote(6, o, 1, steps);
                }
            }
            return;
        }
        boolean bassType = t.type == Song.BASS;
        for (int b = 0; b < s.bars; b++) {
            int deg = degs[b];
            int[] chord = new int[3];
            for (int k = 0; k < 3; k++) chord[k] = key + scale[(deg + 2 * k) % 7];
            // 화음 배치: 근음을 솔3~파#4 사이에 두고 위로 3음·5음
            int base = bassType ? 36 : 55;
            int root = base + (((chord[0] - base) % 12) + 12) % 12;
            int[] v = new int[3];
            v[0] = root;
            for (int k = 1; k < 3; k++) {
                int pc = ((chord[k] % 12) + 12) % 12;
                int p = root;
                while (p % 12 != pc) p++;
                v[k] = p;
            }
            int o = b * 16;
            switch (t.fill) {
                case Song.FILL_PAD:
                    for (int p : v) t.addNote(t.rowOfPitch(p), o, 16, steps);
                    if (!bassType) t.addNote(t.rowOfPitch(root - 12), o, 16, steps);
                    break;
                case Song.FILL_RHYTHM: {
                    int[] hits = {0, 3, 6, 8, 11, 14};
                    int[] lens = {3, 3, 2, 3, 3, 2};
                    for (int h = 0; h < hits.length; h++)
                        for (int p : v) t.addNote(t.rowOfPitch(p), o + hits[h], lens[h], steps);
                    break;
                }
                case Song.FILL_ARP: {
                    int[] seq = {v[0], v[1], v[2], v[0] + 12, v[2], v[1], v[0], v[1]};
                    for (int k = 0; k < 8; k++) t.addNote(t.rowOfPitch(seq[k]), o + k * 2, 2, steps);
                    break;
                }
                default:
                    break;
            }
        }
    }

    private static final String[] CHORD_ROOTS = {"C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B"};

    private static String chordName(int pc, boolean minorKey, int deg) {
        String root = CHORD_ROOTS[((pc % 12) + 12) % 12];
        boolean minorChord;
        if (!minorKey) minorChord = deg == 1 || deg == 2 || deg == 5;
        else minorChord = deg == 0 || deg == 3 || deg == 4;
        boolean dim = (!minorKey && deg == 6) || (minorKey && deg == 1);
        return root + (dim ? "dim" : minorChord ? "m" : "");
    }

    public static String keyName(int key, boolean minor) { return KEY_NAMES[key] + (minor ? "단조" : "장조"); }

    private static int bassPitch(Song.Track bass, int pc) {
        int p = 36 + ((pc % 12) + 12) % 12; // 도2 ~ 시2
        if (p > bass.baseNote + bass.rows - 1) p -= 12;
        return p;
    }

    private static int nearestChordTone(int[] pool, int pc, int idx, int key, int[] scale, int deg) {
        int[] chord = {scale[deg], scale[(deg + 2) % 7], scale[(deg + 4) % 7]};
        for (int dist = 0; dist < pc; dist++) {
            for (int sign = -1; sign <= 1; sign += 2) {
                int i = idx + dist * sign;
                if (i < 0 || i >= pc) continue;
                int rel = ((pool[i] - key) % 12 + 12) % 12;
                for (int c : chord) if (c == rel) return i;
            }
        }
        return idx;
    }
}
