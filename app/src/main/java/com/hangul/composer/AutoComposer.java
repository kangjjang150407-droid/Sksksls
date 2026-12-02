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

        // ----- 드럼 -----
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

        // ----- 베이스 -----
        Song.Track bass = s.tracks[Song.BASS];
        int bp = r.nextInt(3);
        for (int b = 0; b < s.bars; b++) {
            int deg = prog[b % 4];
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

        // ----- 멜로디 -----
        Song.Track m = s.tracks[Song.MELODY];
        int lo = m.baseNote, hi = m.baseNote + m.rows - 1;
        // 음계 음 목록
        int[] pool = new int[32];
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
        return KEY_NAMES[key] + (minor ? "단조" : "장조") + " · 코드 " + PROG_NAMES[pi] + " · BPM " + s.bpm;
    }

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
