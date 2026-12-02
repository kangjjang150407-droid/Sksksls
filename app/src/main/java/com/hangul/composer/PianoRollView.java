package com.hangul.composer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.OverScroller;

/** 음표를 찍는 격자(피아노 롤). 가로 = 시간(16분음표), 세로 = 음 높이. */
public class PianoRollView extends View {

    public interface Listener {
        void onPreview(int track, int row);
        void onEdited();
    }

    public static final int[] TRACK_COLORS = {0xFF8E6BFF, 0xFF3DD6B5, 0xFFFF8A5C,
            0xFF5CA8FF, 0xFFFF5C9E, 0xFFB5E34A, 0xFFFFC94A, 0xFF4AE3E3, 0xFFC77DFF, 0xFFFF7A5C};

    public static int colorOf(int track) { return TRACK_COLORS[track % TRACK_COLORS.length]; }

    private Song song;
    private int trackIdx = 0;
    private int noteLen = 2;
    private int playStep = -1;
    private Listener listener;

    private final float dp;
    private float cellW, cellH;
    private final float keyW, headerH;
    private float offX, offY;
    private float zoom = 1f;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final GestureDetector gd;
    private final ScaleGestureDetector sgd;
    private final OverScroller scroller;

    public PianoRollView(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        keyW = 58 * dp;
        headerH = 26 * dp;
        scroller = new OverScroller(c);
        updateCellSize();
        gd = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) {
                scroller.forceFinished(true);
                return true;
            }
            @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                offX += dx; offY += dy; clampOffsets(); invalidate();
                return true;
            }
            @Override public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                scroller.fling((int) offX, (int) offY, (int) -vx, (int) -vy,
                        0, (int) maxOffX(), 0, (int) maxOffY());
                postInvalidateOnAnimation();
                return true;
            }
            @Override public boolean onSingleTapUp(MotionEvent e) {
                handleTap(e.getX(), e.getY());
                return true;
            }
        });
        sgd = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                float focusStep = (d.getFocusX() - keyW + offX) / cellW;
                zoom = Math.max(0.5f, Math.min(2.2f, zoom * d.getScaleFactor()));
                updateCellSize();
                offX = focusStep * cellW - (d.getFocusX() - keyW);
                clampOffsets();
                invalidate();
                return true;
            }
        });
    }

    private void updateCellSize() {
        cellW = 34 * dp * zoom;
        boolean drum = song != null && trackIdx < song.tracks.length && song.tracks[trackIdx].type == Song.DRUM;
        cellH = (drum ? 40 : 30) * dp;
    }

    public void setListener(Listener l) { listener = l; }

    public void setSong(Song s) {
        song = s;
        if (trackIdx >= s.tracks.length) trackIdx = 0;
        updateCellSize();
        clampOffsets();
        invalidate();
    }

    public void setTrack(int t) {
        trackIdx = Math.max(0, Math.min(t, song.tracks.length - 1));
        t = trackIdx;
        updateCellSize();
        Song.Track tr = song.tracks[t];
        // 가운데 음역이 보이도록
        if (tr.type == Song.DRUM) offY = 0;
        else {
            // 음표가 있으면 음표들이 있는 높이로, 없으면 기본 음역으로
            long sum = 0; int cnt = 0;
            for (int r = 0; r < tr.rows; r++)
                for (int s = 0; s < song.steps(); s++) if (tr.len[r][s] > 0) { sum += r; cnt++; }
            float centerRow = cnt > 0 ? sum / (float) cnt : tr.rowOfPitch(tr.type == Song.BASS ? 40 : 67);
            offY = (centerRow + 0.5f) * cellH - (getHeight() - headerH) / 2f;
        }
        clampOffsets();
        invalidate();
    }

    public void setNoteLen(int l) { noteLen = l; }

    public void setPlayStep(int s) {
        if (s == playStep) return;
        playStep = s;
        if (s >= 0 && getWidth() > 0) { // 화면 밖으로 나가면 따라가기
            float x = s * cellW - offX;
            float vis = getWidth() - keyW;
            if (x < 0 || x + cellW > vis) {
                offX = s * cellW - cellW;
                clampOffsets();
            }
        }
        invalidate();
    }

    private float maxOffX() {
        return Math.max(0, song.steps() * cellW - (getWidth() - keyW) + cellW);
    }

    private float maxOffY() {
        return Math.max(0, song.tracks[trackIdx].rows * cellH - (getHeight() - headerH));
    }

    private void clampOffsets() {
        if (song == null) return;
        offX = Math.max(0, Math.min(offX, maxOffX()));
        offY = Math.max(0, Math.min(offY, maxOffY()));
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (oh == 0 && song != null) setTrack(trackIdx);
        clampOffsets();
    }

    @Override public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            offX = scroller.getCurrX();
            offY = scroller.getCurrY();
            clampOffsets();
            postInvalidateOnAnimation();
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        sgd.onTouchEvent(e);
        if (!sgd.isInProgress()) gd.onTouchEvent(e);
        return true;
    }

    private void handleTap(float x, float y) {
        if (song == null || y < headerH) return;
        Song.Track t = song.tracks[trackIdx];
        int row = (int) ((y - headerH + offY) / cellH);
        if (row < 0 || row >= t.rows) return;
        if (x < keyW) {
            if (listener != null) listener.onPreview(trackIdx, row);
            return;
        }
        int step = (int) ((x - keyW + offX) / cellW);
        if (step < 0 || step >= song.steps()) return;
        int start = t.findNote(row, step);
        if (start >= 0) {
            t.len[row][start] = 0;
        } else {
            t.addNote(row, step, noteLen, song.steps());
            if (listener != null) listener.onPreview(trackIdx, row);
        }
        if (listener != null) listener.onEdited();
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        if (song == null) return;
        int w = getWidth(), h = getHeight();
        Song.Track t = song.tracks[trackIdx];
        int steps = song.steps();
        int color = colorOf(trackIdx);

        c.drawColor(0xFF1B1B29);

        int firstRow = Math.max(0, (int) (offY / cellH));
        int lastRow = Math.min(t.rows - 1, (int) ((offY + h - headerH) / cellH));
        int firstStep = Math.max(0, (int) (offX / cellW));
        int lastStep = Math.min(steps - 1, (int) ((offX + w - keyW) / cellW));

        c.save();
        c.clipRect(keyW, headerH, w, h);
        // 행 배경
        for (int r = firstRow; r <= lastRow; r++) {
            float y = headerH + r * cellH - offY;
            boolean dark = t.type != Song.DRUM && Song.isBlackKey(t.pitchOfRow(r));
            p.setColor(dark ? 0xFF181824 : (r % 2 == 0 ? 0xFF242436 : 0xFF212132));
            c.drawRect(keyW, y, w, y + cellH, p);
            if (t.type != Song.DRUM && t.pitchOfRow(r) % 12 == 0) {
                p.setColor(0xFF3A3A55);
                c.drawRect(keyW, y + cellH - 1.5f * dp, w, y + cellH, p);
            }
        }
        // 마디 번갈아 음영
        for (int b = 0; b < song.bars; b++) {
            if (b % 2 == 1) {
                float x0 = keyW + b * 16 * cellW - offX;
                p.setColor(0x10FFFFFF);
                c.drawRect(x0, headerH, x0 + 16 * cellW, h, p);
            }
        }
        // 재생 위치
        if (playStep >= 0 && playStep < steps) {
            float x = keyW + playStep * cellW - offX;
            p.setColor(0x40FFB547);
            c.drawRect(x, headerH, x + cellW, h, p);
        }
        // 세로선
        for (int s = firstStep; s <= lastStep + 1; s++) {
            float x = keyW + s * cellW - offX;
            if (s % 16 == 0) { p.setColor(0xFF6A6A90); p.setStrokeWidth(2 * dp); }
            else if (s % 4 == 0) { p.setColor(0xFF3F3F5C); p.setStrokeWidth(1.2f * dp); }
            else { p.setColor(0xFF2C2C42); p.setStrokeWidth(1); }
            c.drawLine(x, headerH, x, h, p);
        }
        // 가사: 멜로디 음표마다 한 음절
        java.util.Map<Long, String> lyricAt = null;
        if (trackIdx == Song.MELODY && song.lyrics != null && !song.lyrics.isEmpty()) {
            lyricAt = new java.util.HashMap<>();
            java.util.List<String> syl = VocalSynth.splitLyrics(song.lyrics);
            java.util.List<int[]> vn = VocalSynth.vocalNotes(song);
            for (int i = 0; i < vn.size() && i < syl.size(); i++)
                lyricAt.put((long) vn.get(i)[0] * 1000 + t.rowOfPitch(vn.get(i)[2]), syl.get(i));
        }
        // 음표
        float pad = 2 * dp, rad = 5 * dp;
        for (int r = firstRow; r <= lastRow; r++) {
            float y = headerH + r * cellH - offY;
            for (int s = 0; s <= lastStep; s++) {
                int l = t.len[r][s];
                if (l <= 0) continue;
                if (s + l <= firstStep) continue;
                float x = keyW + s * cellW - offX;
                rect.set(x + pad, y + pad, x + l * cellW - pad, y + cellH - pad);
                boolean active = playStep >= s && playStep < s + l;
                p.setColor(active ? 0xFFFFD27A : color);
                c.drawRoundRect(rect, rad, rad, p);
                String lyr = lyricAt == null ? null : lyricAt.get((long) s * 1000 + r);
                if (lyr != null) {
                    p.setColor(0xFFFFFFFF);
                    p.setTextSize(14 * dp);
                    p.setFakeBoldText(true);
                    c.drawText(lyr, rect.left + 4 * dp, rect.centerY() + 5 * dp, p);
                    p.setFakeBoldText(false);
                    float lw = p.measureText(lyr);
                    if (l * cellW > lw + 44 * dp) {
                        p.setColor(0xCC000000);
                        p.setTextSize(10 * dp);
                        c.drawText(Song.noteName(t.pitchOfRow(r)), rect.left + lw + 9 * dp, rect.centerY() + 4 * dp, p);
                    }
                } else if (l * cellW > 40 * dp && t.type != Song.DRUM) {
                    p.setColor(0xCC000000);
                    p.setTextSize(11 * dp);
                    c.drawText(Song.noteName(t.pitchOfRow(r)), rect.left + 5 * dp, rect.centerY() + 4 * dp, p);
                }
            }
        }
        c.restore();

        // 상단 마디 번호
        c.save();
        c.clipRect(keyW, 0, w, headerH);
        p.setColor(0xFF14141F);
        c.drawRect(keyW, 0, w, headerH, p);
        p.setTextSize(12 * dp);
        for (int b = 0; b < song.bars; b++) {
            float x = keyW + b * 16 * cellW - offX;
            p.setColor(0xFFB8B8D8);
            c.drawText((b + 1) + "마디", x + 5 * dp, headerH - 8 * dp, p);
            for (int k = 1; k < 4; k++) {
                p.setColor(0xFF55557A);
                c.drawText("·", x + k * 4 * cellW - 2 * dp, headerH - 8 * dp, p);
            }
        }
        if (playStep >= 0) {
            float x = keyW + playStep * cellW - offX;
            p.setColor(0xFFFFB547);
            c.drawRect(x, headerH - 4 * dp, x + cellW, headerH, p);
        }
        c.restore();

        // 왼쪽 건반 / 드럼 이름
        c.save();
        c.clipRect(0, headerH, keyW, h);
        for (int r = firstRow; r <= lastRow; r++) {
            float y = headerH + r * cellH - offY;
            String label;
            int bg, fg;
            if (t.type == Song.DRUM) {
                label = Song.DRUM_NAMES[r];
                bg = 0xFF2E2E46; fg = 0xFFFFFFFF;
            } else {
                int pitch = t.pitchOfRow(r);
                label = Song.noteName(pitch);
                boolean black = Song.isBlackKey(pitch);
                bg = black ? 0xFF15151C : 0xFFEDEDF5;
                fg = black ? 0xFFCCCCDD : 0xFF222233;
            }
            p.setColor(bg);
            c.drawRect(0, y, keyW, y + cellH, p);
            p.setColor(0xFF000000);
            c.drawRect(0, y + cellH - 1, keyW, y + cellH, p);
            p.setColor(fg);
            p.setTextSize((t.type == Song.DRUM ? 13 : 12) * dp);
            c.drawText(label, 8 * dp, y + cellH / 2 + 4.5f * dp, p);
        }
        c.restore();
        p.setColor(0xFF14141F);
        c.drawRect(0, 0, keyW, headerH, p);
        p.setColor(color);
        p.setTextSize(11 * dp);
        String tn = t.name;
        if (p.measureText(tn) > keyW - 8 * dp) tn = tn.substring(0, Math.min(tn.length(), 3)) + "…";
        c.drawText(tn, 6 * dp, headerH - 8 * dp, p);
    }
}
