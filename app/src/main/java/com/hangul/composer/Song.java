package com.hangul.composer;

import org.json.JSONArray;
import org.json.JSONObject;

/** 곡 데이터: 멜로디 / 베이스 / 드럼 3개 트랙, 16분음표 단위 격자. */
public class Song {
    public static final int MELODY = 0, BASS = 1, DRUM = 2;
    /** 트랙 종류: 추가 악기 트랙 (멜로디처럼 도2~도7) */
    public static final int INST = 3;
    public static final int MAX_TRACKS = 10;
    /** 앞의 3개(멜로디·베이스·드럼)는 기본 트랙이라 삭제할 수 없음 */
    public static final int BASE_TRACKS = 3;
    public static final int STEPS_PER_BAR = 16;
    public static final int MAX_BARS = 32;
    public static final int MAX_STEPS = MAX_BARS * STEPS_PER_BAR;

    public static final String[] NOTE_NAMES =
            {"도", "도#", "레", "레#", "미", "파", "파#", "솔", "솔#", "라", "라#", "시"};
    public static final String[] DRUM_NAMES = {"킥", "스네어", "클랩", "하이햇", "오픈햇", "탐",
            "크래시", "라이드", "림샷", "탬버린", "쉐이커", "카우벨", "콩가", "장구 쿵", "장구 덕", "북"};
    /** 자동 채우기 방식 */
    public static final int FILL_NONE = 0, FILL_PAD = 1, FILL_RHYTHM = 2, FILL_ARP = 3,
            FILL_PERC = 4, FILL_JANGGU = 5;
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
    public Track[] tracks;

    public Song() {
        tracks = new Track[]{
                new Track(MELODY, 61, 36, 0),   // 도2 ~ 도7 (남녀 목소리 음역 모두)
                new Track(BASS, 25, 28, 1),     // 미1 ~ 미3
                new Track(DRUM, DRUM_NAMES.length, 0, 0)
        };
        tracks[BASS].volume = 0.85f;
        for (int i = 0; i < 3; i++) tracks[i].name = TRACK_NAMES[i];
    }

    public static Track newTrack(int type, String name, int instrument) {
        Track t = type == DRUM ? new Track(DRUM, DRUM_NAMES.length, 0, 0)
                : type == BASS ? new Track(BASS, 25, 28, instrument)
                : new Track(INST, 61, 36, instrument);
        t.name = name;
        t.volume = 0.7f;
        return t;
    }

    public int addTrack(Track t) {
        if (tracks.length >= MAX_TRACKS) return -1;
        Track[] n = java.util.Arrays.copyOf(tracks, tracks.length + 1);
        n[tracks.length] = t;
        tracks = n;
        return tracks.length - 1;
    }

    public void removeTrack(int idx) {
        if (idx < BASE_TRACKS || idx >= tracks.length) return;
        Track[] n = new Track[tracks.length - 1];
        for (int i = 0, j = 0; i < tracks.length; i++) if (i != idx) n[j++] = tracks[i];
        tracks = n;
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
        public String name = "";
        public int fill = FILL_NONE;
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
            to.put("type", t.type);
            to.put("name", t.name);
            to.put("fill", t.fill);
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
            for (int i = 0; i < Math.min(ts.length(), MAX_TRACKS); i++) {
                JSONObject to = ts.getJSONObject(i);
                if (i >= s.tracks.length) {
                    int type = to.optInt("type", INST);
                    s.addTrack(newTrack(type == MELODY ? INST : type, "악기", 0));
                }
                Track t = s.tracks[i];
                String nm = to.optString("name", "");
                if (!nm.isEmpty()) t.name = nm;
                t.fill = to.optInt("fill", FILL_NONE);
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
