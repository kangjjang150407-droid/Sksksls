package com.hangul.composer;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** WAV / MIDI 파일 생성 */
public class FileExport {

    public static byte[] wav(short[] pcm) {
        int dataLen = pcm.length * 2;
        byte[] b = new byte[44 + dataLen];
        putStr(b, 0, "RIFF"); putInt(b, 4, 36 + dataLen); putStr(b, 8, "WAVE");
        putStr(b, 12, "fmt "); putInt(b, 16, 16); putShort(b, 20, 1); putShort(b, 22, 1);
        putInt(b, 24, Synth.SR); putInt(b, 28, Synth.SR * 2); putShort(b, 32, 2); putShort(b, 34, 16);
        putStr(b, 36, "data"); putInt(b, 40, dataLen);
        int o = 44;
        for (short s : pcm) { b[o++] = (byte) s; b[o++] = (byte) (s >> 8); }
        return b;
    }

    private static final int[] GM_PROGRAM = {0, 81, 16, 25, 10, 48, 80, 73};
    private static final int[] GM_DRUM = {36, 38, 39, 42, 46, 45};

    public static byte[] midi(Song song) {
        final int tpq = 96, tps = tpq / 4;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int nTracks = 1 + song.tracks.length;
        writeStr(out, "MThd"); writeInt(out, 6); writeShort(out, 1); writeShort(out, nTracks); writeShort(out, tpq);

        // 템포 트랙
        ByteArrayOutputStream t0 = new ByteArrayOutputStream();
        int mpq = 60000000 / song.bpm;
        vlq(t0, 0); t0.write(0xFF); t0.write(0x51); t0.write(3);
        t0.write(mpq >> 16); t0.write(mpq >> 8); t0.write(mpq);
        vlq(t0, 0); t0.write(0xFF); t0.write(0x58); t0.write(4); t0.write(4); t0.write(2); t0.write(24); t0.write(8);
        metaName(t0, song.name);
        vlq(t0, 0); t0.write(0xFF); t0.write(0x2F); t0.write(0);
        chunk(out, t0.toByteArray());

        for (int ti = 0; ti < song.tracks.length; ti++) {
            Song.Track t = song.tracks[ti];
            int ch = t.type == Song.DRUM ? 9 : ti;
            ByteArrayOutputStream tb = new ByteArrayOutputStream();
            metaName(tb, Song.TRACK_NAMES[ti]);
            if (t.type != Song.DRUM) {
                int prog = t.type == Song.BASS ? (t.instrument == 3 ? 33 : 38) : GM_PROGRAM[t.instrument];
                vlq(tb, 0); tb.write(0xC0 | ch); tb.write(prog);
            }
            List<long[]> ev = new ArrayList<>(); // {tick, isOn(1)/off(0), note, vel}
            int vel = Math.max(1, Math.min(127, (int) (t.volume * 127)));
            for (int r = 0; r < t.rows; r++)
                for (int s = 0; s < song.steps(); s++) {
                    int l = t.len[r][s];
                    if (l <= 0) continue;
                    int note = t.type == Song.DRUM ? GM_DRUM[r] : t.pitchOfRow(r);
                    l = Math.min(l, song.steps() - s);
                    ev.add(new long[]{(long) s * tps, 1, note, vel});
                    ev.add(new long[]{(long) (s + l) * tps - (t.type == Song.DRUM ? tps / 2 : 1), 0, note, 0});
                }
            Collections.sort(ev, (a, b) -> a[0] != b[0] ? Long.compare(a[0], b[0]) : Long.compare(a[1], b[1]));
            long last = 0;
            for (long[] e : ev) {
                vlq(tb, (int) (e[0] - last)); last = e[0];
                tb.write((e[1] == 1 ? 0x90 : 0x80) | ch); tb.write((int) e[2]); tb.write((int) e[3]);
            }
            vlq(tb, 0); tb.write(0xFF); tb.write(0x2F); tb.write(0);
            chunk(out, tb.toByteArray());
        }
        return out.toByteArray();
    }

    private static void metaName(ByteArrayOutputStream o, String name) {
        byte[] nb;
        try { nb = name.getBytes("UTF-8"); } catch (Exception e) { nb = new byte[0]; }
        vlq(o, 0); o.write(0xFF); o.write(0x03); vlq(o, nb.length); o.write(nb, 0, nb.length);
    }

    private static void chunk(ByteArrayOutputStream out, byte[] data) {
        writeStr(out, "MTrk"); writeInt(out, data.length); out.write(data, 0, data.length);
    }

    private static void vlq(ByteArrayOutputStream o, int v) {
        int buf = v & 0x7F;
        while ((v >>= 7) > 0) { buf <<= 8; buf |= ((v & 0x7F) | 0x80); }
        while (true) { o.write(buf & 0xFF); if ((buf & 0x80) != 0) buf >>= 8; else break; }
    }

    private static void writeStr(ByteArrayOutputStream o, String s) { for (char c : s.toCharArray()) o.write(c); }
    private static void writeInt(ByteArrayOutputStream o, int v) { o.write(v >> 24); o.write(v >> 16); o.write(v >> 8); o.write(v); }
    private static void writeShort(ByteArrayOutputStream o, int v) { o.write(v >> 8); o.write(v); }
    private static void putStr(byte[] b, int o, String s) { for (int i = 0; i < 4; i++) b[o + i] = (byte) s.charAt(i); }
    private static void putInt(byte[] b, int o, int v) { for (int i = 0; i < 4; i++) b[o + i] = (byte) (v >> (8 * i)); }
    private static void putShort(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); }
}
