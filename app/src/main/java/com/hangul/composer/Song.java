package com.hangul.composer;

import org.json.JSONArray;
import org.json.JSONObject;

/** 곡 데이터: 멜로디 / 베이스 / 드럼 3개 트랙, 16분음표 단위 격자. */
public class Song {
    public static final int MELODY = 0, BASS = 1, DRUM = 2;
    public static final int STEPS_PER_BAR = 16;
    public static final int MAX_BARS = 32;
    public static final int MAX_STEPS = MAX_BARS * STEPS_PER_BAR;

    public static final String[] NOTE_NAMES =
            {"도", "도#", "레", "레#", "미", "파", "파#", "솔", "솔#", "라", "라#", "시"};
    public static final String[] DRUM_NAMES = {"킥", "스네어", "클랩", "하이햇", "오픈햇", "탐"};
    public static final String[] TRACK_NAMES = {"멜로디", "베이스", "드럼"};

    public String name = "새 노래";
    public int bpm = 110;
    public int bars = 4;
    /** 노래 가사 (한 글자 = 멜로디 음표 하나) */
    public String lyrics = "";
    public boolean vocalOn = false;
    public int vocalOctave = 0;
    public float vocalVolume = 0.9f;
    public String vocalVoice = null;
    public final Track[] tracks;

    public Song() {
        tracks = new Track[]{
                new Track(MELODY, 61, 36, 0),   // 도2 ~ 도7 (남녀 목소리 음역 모두)
                new Track(BASS, 25, 28, 1),     // 미1 ~ 미3
                new Track(DRUM, 6, 0, 0)
        };
        tracks[BASS].volume = 0.85f;
    }

    public int steps() { return bars * STEPS_PER_BAR; }

    public static String noteName(int midi) {
        return NOTE_NAMES[midi % 12] + (midi / 12 - 1);
    }

    public static boolean isBlackKey(int midi) {
        int n = midi % 12;
        return n == 1 || n == 3 || n == 6 || n == 8 || n == 10;
    }

    public static class Track {
        public final int type, rows, baseNote;
        public int instrument;
        public float volume = 0.8f;
        public boolean muted = false;
        /** len[row][step] > 0 이면 그 칸에서 시작하는 음표의 길이(스텝 수). */
        public final int[][] len;

        Track(int type, int rows, int baseNote, int instrument) {
            this.type = type;
            this.rows = rows;
            this.baseNote = baseNote;
            this.instrument = instrument;
            len = new int[rows][MAX_STEPS];
        }

        public int pitchOfRow(int row) { return baseNote + (rows - 1 - row); }

        public int rowOfPitch(int pitch) { return rows - 1 - (pitch - baseNote); }

        /** (row, step)을 덮고 있는 음표의 시작 스텝, 없으면 -1 */
        public int findNote(int row, int step) {
            for (int s = step; s >= 0; s--) {
                int l = len[row][s];
                if (l > 0) return (s + l > step) ? s : -1;
            }
            return -1;
        }

        public void addNote(int row, int step, int length, int maxSteps) {
            if (row < 0 || row >= rows || step < 0 || step >= maxSteps) return;
            if (type == DRUM) length = 1;
            length = Math.max(1, Math.min(length, maxSteps - step));
            int cover = findNote(row, step);
            if (cover >= 0 && cover < step) len[row][cover] = step - cover; // 앞 음표 자르기
            for (int s = step; s < step + length; s++) len[row][s] = 0;
            len[row][step] = length;
        }

        public void clear() {
            for (int[] r : len) java.util.Arrays.fill(r, 0);
        }

        public boolean isEmpty() {
            for (int[] r : len) for (int v : r) if (v > 0) return false;
            return true;
        }
    }

    // ---------- JSON 저장 / 불러오기 ----------

    public JSONObject toJson() throws Exception {
        JSONObject o = new JSONObject();
        o.put("v", 2);
        o.put("name", name);
        o.put("bpm", bpm);
        o.put("bars", bars);
        o.put("lyrics", lyrics);
        o.put("vocalOn", vocalOn);
        o.put("vocalOctave", vocalOctave);
        o.put("vocalVolume", (double) vocalVolume);
        if (vocalVoice != null) o.put("vocalVoice", vocalVoice);
        JSONArray ts = new JSONArray();
        for (Track t : tracks) {
            JSONObject to = new JSONObject();
            to.put("instrument", t.instrument);
            to.put("volume", (double) t.volume);
            to.put("muted", t.muted);
            JSONArray notes = new JSONArray();
            for (int r = 0; r < t.rows; r++)
                for (int s = 0; s < MAX_STEPS; s++)
                    if (t.len[r][s] > 0) {
                        JSONArray n = new JSONArray();
                        n.put(r); n.put(s); n.put(t.len[r][s]);
                        notes.put(n);
                    }
            to.put("notes", notes);
            ts.put(to);
        }
        o.put("tracks", ts);
        return o;
    }

    public static Song fromJson(JSONObject o) throws Exception {
        Song s = new Song();
        s.name = o.optString("name", "새 노래");
        s.bpm = clamp(o.optInt("bpm", 110), 40, 240);
        s.bars = clamp(o.optInt("bars", 4), 1, MAX_BARS);
        s.lyrics = o.optString("lyrics", "");
        s.vocalOn = o.optBoolean("vocalOn", false);
        s.vocalOctave = clamp(o.optInt("vocalOctave", 0), -2, 2);
        s.vocalVolume = (float) o.optDouble("vocalVolume", 0.9);
        s.vocalVoice = o.has("vocalVoice") ? o.optString("vocalVoice") : null;
        int ver = o.optInt("v", 1);
        JSONArray ts = o.optJSONArray("tracks");
        if (ts != null) {
            for (int i = 0; i < Math.min(ts.length(), s.tracks.length); i++) {
                JSONObject to = ts.getJSONObject(i);
                Track t = s.tracks[i];
                t.instrument = clamp(to.optInt("instrument", t.instrument), 0, Synth.INSTRUMENTS.length - 1);
                t.volume = (float) to.optDouble("volume", t.volume);
                t.muted = to.optBoolean("muted", false);
                JSONArray notes = to.optJSONArray("notes");
                if (notes == null) continue;
                for (int k = 0; k < notes.length(); k++) {
                    JSONArray n = notes.getJSONArray(k);
                    int r = n.getInt(0), st = n.getInt(1), l = n.getInt(2);
                    if (ver < 2 && i == MELODY) r = t.rowOfPitch(60 + 24 - r); // v1: 멜로디 도4~도6, 25줄
                    if (r >= 0 && r < t.rows && st >= 0 && st < MAX_STEPS && l > 0)
                        t.len[r][st] = Math.min(l, MAX_STEPS - st);
                }
            }
        }
        return s;
    }

    static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
}
