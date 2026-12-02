package com.hangul.composer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;

public class MainActivity extends Activity implements PianoRollView.Listener {

    private static final int BG = 0xFF14141F;
    private static final int PANEL = 0xFF23233A;
    private static final int ACCENT = 0xFF7C5CFF;
    private static final int[] LEN_VALUES = {1, 2, 3, 4, 6, 8, 16};
    private static final String[] LEN_NAMES =
            {"16분음표", "8분음표", "점8분음표", "4분음표", "점4분음표", "2분음표", "온음표"};

    private Song song = new Song();
    private AudioEngine engine;
    private PianoRollView roll;
    private TextView playBtn, bpmText, barsText, titleText, muteBtn;
    private LinearLayout tabsRow;
    private HorizontalScrollView tabsScroll;
    private final int[] instOrder = Synth.displayOrder();
    private Spinner instSpinner, lenSpinner;
    private SeekBar volBar;
    private LinearLayout instBox;
    private int curTrack = 0;
    private boolean suppressUi = false;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private float dp;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            roll.setPlayStep(engine.currentStep());
            handler.postDelayed(this, 30);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = getResources().getDisplayMetrics().density;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        loadAutosave();
        engine = new AudioEngine(song);
        buildUi();
        refreshAll();
        if (getSharedPreferences("app", MODE_PRIVATE).getBoolean("firstRun", true)) {
            getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("firstRun", false).apply();
            handler.postDelayed(this::showHelp, 400);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        engine.start();
        handler.post(ticker);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (ttsBank != null) ttsBank.shutdown();
    }

    @Override protected void onPause() {
        super.onPause();
        handler.removeCallbacks(ticker);
        engine.stop();
        engine.stopEngine();
        updatePlayButton();
        autosave();
    }

    // ================= UI 구성 =================

    private int px(float v) { return Math.round(v * dp); }

    private TextView button(String text, int bg, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(14);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(px(12), px(8), px(12), px(8));
        t.setBackground(round(bg));
        t.setOnClickListener(l);
        return t;
    }

    private GradientDrawable round(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(px(10));
        return g;
    }

    private LinearLayout.LayoutParams lp(int w, int h, float weight, int margin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h, weight);
        p.setMargins(px(margin), px(margin), px(margin), px(margin));
        return p;
    }

    private TextView label(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(0xFFB8B8D8);
        t.setTextSize(12);
        t.setPadding(px(6), 0, px(4), 0);
        return t;
    }

    private void buildUi() {
        int WC = ViewGroup.LayoutParams.WRAP_CONTENT, MP = ViewGroup.LayoutParams.MATCH_PARENT;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        // ---- 상단 바 ----
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(px(8), px(6), px(6), px(2));
        titleText = new TextView(this);
        titleText.setTextColor(Color.WHITE);
        titleText.setTextSize(18);
        titleText.setTypeface(Typeface.DEFAULT_BOLD);
        titleText.setSingleLine(true);
        titleText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleText.setOnClickListener(v -> renameDialog());
        top.addView(titleText, new LinearLayout.LayoutParams(0, WC, 1));
        playBtn = button("▶ 재생", 0xFF2FB36E, v -> togglePlay());
        top.addView(playBtn, lp(WC, WC, 0, 3));
        TextView menu = button("☰", PANEL, this::showMenu);
        top.addView(menu, lp(WC, WC, 0, 3));
        root.addView(top);

        // ---- 작곡 도우미 ----
        LinearLayout actions = new LinearLayout(this);
        actions.setPadding(px(6), 0, px(6), 0);
        actions.addView(button("🎲 자동", ACCENT, v -> autoCompose()), lp(0, WC, 1, 3));
        actions.addView(button("🎤 오디오→작곡", 0xFFE0662F, v -> pickAudio()), lp(0, WC, 1, 3));
        actions.addView(button("🎙 노래(가사)", 0xFFD94A8C, v -> lyricsDialog()), lp(0, WC, 1, 3));
        root.addView(actions);

        // ---- 템포 / 마디 ----
        LinearLayout row2 = new LinearLayout(this);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        row2.setPadding(px(6), 0, px(6), 0);
        row2.addView(button("−", PANEL, v -> changeBpm(-5)), lp(px(44), WC, 0, 3));
        bpmText = new TextView(this);
        bpmText.setTextColor(Color.WHITE);
        bpmText.setGravity(Gravity.CENTER);
        bpmText.setTextSize(14);
        bpmText.setOnClickListener(v -> bpmDialog());
        row2.addView(bpmText, new LinearLayout.LayoutParams(px(92), WC));
        row2.addView(button("+", PANEL, v -> changeBpm(5)), lp(px(44), WC, 0, 3));
        View sp = new View(this);
        row2.addView(sp, new LinearLayout.LayoutParams(0, 1, 1));
        row2.addView(button("−", PANEL, v -> changeBars(-1)), lp(px(44), WC, 0, 3));
        barsText = new TextView(this);
        barsText.setTextColor(Color.WHITE);
        barsText.setGravity(Gravity.CENTER);
        barsText.setTextSize(14);
        row2.addView(barsText, new LinearLayout.LayoutParams(px(64), WC));
        row2.addView(button("+", PANEL, v -> changeBars(1)), lp(px(44), WC, 0, 3));
        root.addView(row2);

        // ---- 트랙 탭 ----
        tabsScroll = new HorizontalScrollView(this);
        tabsScroll.setHorizontalScrollBarEnabled(false);
        tabsRow = new LinearLayout(this);
        tabsRow.setPadding(px(6), px(2), px(6), 0);
        tabsScroll.addView(tabsRow);
        root.addView(tabsScroll);

        // ---- 트랙 옵션 ----
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout opts = new LinearLayout(this);
        opts.setGravity(Gravity.CENTER_VERTICAL);
        opts.setPadding(px(6), 0, px(6), px(4));

        instBox = new LinearLayout(this);
        instBox.setGravity(Gravity.CENTER_VERTICAL);
        instBox.addView(label("악기"));
        instSpinner = new Spinner(this);
        String[] instNames = new String[instOrder.length];
        for (int i = 0; i < instOrder.length; i++) instNames[i] = Synth.displayName(instOrder[i]);
        instSpinner.setAdapter(adapter(instNames));
        instSpinner.setOnItemSelectedListener(new SimpleSelect(pos -> {
            int inst = instOrder[pos];
            if (suppressUi || song.tracks[curTrack].instrument == inst) return;
            song.tracks[curTrack].instrument = inst;
            Song.Track ct = song.tracks[curTrack];
            onPreview(curTrack, ct.rowOfPitch(ct.type == Song.BASS ? 40 : 67));
        }));
        instBox.addView(instSpinner);
        opts.addView(instBox);

        opts.addView(label("음 길이"));
        lenSpinner = new Spinner(this);
        lenSpinner.setAdapter(adapter(LEN_NAMES));
        lenSpinner.setSelection(1);
        lenSpinner.setOnItemSelectedListener(new SimpleSelect(pos -> roll.setNoteLen(LEN_VALUES[pos])));
        opts.addView(lenSpinner);

        opts.addView(label("볼륨"));
        volBar = new SeekBar(this);
        volBar.setMax(100);
        volBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) {
                if (user) song.tracks[curTrack].volume = v / 100f;
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        opts.addView(volBar, new LinearLayout.LayoutParams(px(120), WC));
        muteBtn = button("🔊", PANEL, v -> {
            Song.Track t = song.tracks[curTrack];
            t.muted = !t.muted;
            refreshTrackUi();
            rebuildTabs();
        });
        opts.addView(muteBtn, lp(WC, WC, 0, 3));
        opts.addView(button("지우기", 0xFF7A2E3A, v -> confirmClearTrack()), lp(WC, WC, 0, 3));
        hs.addView(opts);
        root.addView(hs);

        // ---- 피아노 롤 ----
        roll = new PianoRollView(this);
        roll.setSong(song);
        roll.setListener(this);
        roll.setNoteLen(LEN_VALUES[1]);
        root.addView(roll, new LinearLayout.LayoutParams(MP, 0, 1));

        TextView hint = new TextView(this);
        hint.setText("칸 탭: 음표 추가/삭제 · 왼쪽 건반 탭: 미리듣기 · 드래그: 이동 · 두 손가락: 확대");
        hint.setTextColor(0xFF8080A0);
        hint.setTextSize(11);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(px(4), px(4), px(4), px(6));
        root.addView(hint);

        setContentView(root);
    }

    private ArrayAdapter<String> adapter(String[] items) {
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        return a;
    }

    interface IntCb { void call(int v); }

    static class SimpleSelect implements AdapterView.OnItemSelectedListener {
        final IntCb cb;
        SimpleSelect(IntCb cb) { this.cb = cb; }
        @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { cb.call(pos); }
        @Override public void onNothingSelected(AdapterView<?> p) { }
    }

    // ================= 상태 갱신 =================

    private void refreshAll() {
        titleText.setText("🎵 " + song.name);
        bpmText.setText("BPM " + song.bpm);
        barsText.setText(song.bars + "마디");
        roll.setSong(song);
        engine.setSong(song);
        selectTrack(curTrack);
    }

    private void selectTrack(int t) {
        curTrack = Math.max(0, Math.min(t, song.tracks.length - 1));
        rebuildTabs();
        roll.setTrack(curTrack);
        refreshTrackUi();
    }

    /** 트랙 탭 다시 그리기: 트랙마다 버튼 + 끝에 [＋ 악기 추가] */
    private void rebuildTabs() {
        tabsRow.removeAllViews();
        int WC = ViewGroup.LayoutParams.WRAP_CONTENT;
        for (int i = 0; i < song.tracks.length; i++) {
            final int ti = i;
            Song.Track t = song.tracks[i];
            String label = t.name + (t.muted ? " 🔇" : "");
            TextView b = button(label, i == curTrack ? PianoRollView.colorOf(i) : PANEL, v -> selectTrack(ti));
            b.setOnLongClickListener(v -> { trackMenu(ti); return true; });
            b.setMinWidth(px(72));
            tabsRow.addView(b, lp(WC, WC, 0, 3));
        }
        if (song.tracks.length < Song.MAX_TRACKS)
            tabsRow.addView(button("＋ 악기 추가", 0xFF2E5E4E, v -> addTrackDialog()), lp(WC, WC, 0, 3));
        final int sel = curTrack;
        tabsScroll.post(() -> {
            View c = tabsRow.getChildAt(sel);
            if (c != null && (c.getLeft() < tabsScroll.getScrollX()
                    || c.getRight() > tabsScroll.getScrollX() + tabsScroll.getWidth()))
                tabsScroll.smoothScrollTo(Math.max(0, c.getLeft() - px(20)), 0);
        });
    }

    // ---- 악기(트랙) 추가 ----
    private static final Object[][] TRACK_PRESETS = {
            // {보여줄 이름, 트랙 이름, 종류, 악기, 채우기}
            {"🎹 피아노 반주 (리듬 코드)", "피아노", Song.INST, 0, Song.FILL_RHYTHM},
            {"🎹 일렉피아노 (길게 깔기)", "일렉피아노", Song.INST, 8, Song.FILL_PAD},
            {"🎻 스트링 (길게 깔기)", "스트링", Song.INST, 5, Song.FILL_PAD},
            {"🎛 신스 패드 (길게 깔기)", "신스패드", Song.INST, 21, Song.FILL_PAD},
            {"🎸 기타 아르페지오", "기타", Song.INST, 3, Song.FILL_ARP},
            {"🎸 일렉기타 (리듬 코드)", "일렉기타", Song.INST, 14, Song.FILL_RHYTHM},
            {"🪕 하프 아르페지오", "하프", Song.INST, 13, Song.FILL_ARP},
            {"🎺 브라스 (리듬 코드)", "브라스", Song.INST, 17, Song.FILL_RHYTHM},
            {"🎤 합창 (길게 깔기)", "합창", Song.INST, 23, Song.FILL_PAD},
            {"🔔 마림바 아르페지오", "마림바", Song.INST, 11, Song.FILL_ARP},
            {"🇰🇷 가야금 아르페지오", "가야금", Song.INST, 24, Song.FILL_ARP},
            {"🇰🇷 해금 (길게 깔기)", "해금", Song.INST, 26, Song.FILL_PAD},
            {"🥁 퍼커션 (쉐이커·탬버린·콩가)", "퍼커션", Song.DRUM, 0, Song.FILL_PERC},
            {"🇰🇷 장구 장단", "장구", Song.DRUM, 0, Song.FILL_JANGGU},
            {"✏️ 빈 악기 트랙 (직접 찍기)", "악기", Song.INST, 0, Song.FILL_NONE},
            {"✏️ 빈 드럼 트랙 (직접 찍기)", "타악기", Song.DRUM, 0, Song.FILL_NONE},
    };

    private void addTrackDialog() {
        if (song.tracks.length >= Song.MAX_TRACKS) { toast("트랙은 최대 " + Song.MAX_TRACKS + "개까지예요."); return; }
        String[] items = new String[TRACK_PRESETS.length];
        for (int i = 0; i < items.length; i++) items[i] = (String) TRACK_PRESETS[i][0];
        new AlertDialog.Builder(this).setTitle("＋ 어떤 악기를 추가할까요?")
                .setItems(items, (d, w) -> {
                    Object[] pr = TRACK_PRESETS[w];
                    Song.Track t = Song.newTrack((Integer) pr[2], uniqueName((String) pr[1]), (Integer) pr[3]);
                    t.fill = (Integer) pr[4];
                    int idx = song.addTrack(t);
                    if (idx < 0) return;
                    if (t.fill != Song.FILL_NONE) {
                        AutoComposer.fillTrack(song, idx);
                        boolean noMelody = song.tracks[Song.MELODY].isEmpty();
                        toast(noMelody ? "멜로디가 아직 없어서 기본 코드로 채웠어요. 멜로디를 만든 뒤 탭을 길게 눌러 '다시 채우기' 하세요."
                                : "멜로디 코드에 맞춰 자동으로 채웠어요. 탭을 길게 누르면 메뉴가 나와요.");
                    }
                    selectTrack(idx);
                })
                .setNegativeButton("취소", null).show();
    }

    private String uniqueName(String base) {
        String n = base;
        int k = 2;
        boolean dup = true;
        while (dup) {
            dup = false;
            for (Song.Track t : song.tracks) if (t.name.equals(n)) { dup = true; n = base + k++; break; }
        }
        return n;
    }

    private static final String[] FILL_NAMES_INST = {"직접 찍기 (자동 채우기 없음)", "길게 깔기 (패드)", "리듬 코드", "아르페지오"};
    private static final String[] FILL_NAMES_DRUM = {"직접 찍기 (자동 채우기 없음)", "퍼커션 패턴", "장구 장단"};

    private void trackMenu(int ti) {
        final Song.Track t = song.tracks[ti];
        final boolean extra = ti >= Song.BASE_TRACKS;
        java.util.List<String> items = new java.util.ArrayList<>();
        items.add("✏️ 이름 바꾸기");
        items.add(t.muted ? "🔊 음소거 해제" : "🔇 음소거");
        if (extra) {
            items.add("🪄 자동 채우기 방식 바꾸기");
            if (t.fill != Song.FILL_NONE) items.add("🔄 멜로디에 맞춰 다시 채우기");
        }
        items.add("📄 트랙 복제");
        if (extra) items.add("🗑 트랙 삭제");
        new AlertDialog.Builder(this).setTitle(t.name)
                .setItems(items.toArray(new String[0]), (d, w) -> {
                    String it = items.get(w);
                    if (it.startsWith("✏️")) {
                        EditText e = new EditText(this);
                        e.setText(t.name);
                        e.setSelectAllOnFocus(true);
                        new AlertDialog.Builder(this).setTitle("트랙 이름").setView(e)
                                .setPositiveButton("확인", (d2, w2) -> {
                                    String n = e.getText().toString().trim();
                                    if (!n.isEmpty()) t.name = n.length() > 12 ? n.substring(0, 12) : n;
                                    rebuildTabs();
                                    roll.invalidate();
                                }).setNegativeButton("취소", null).show();
                    } else if (it.startsWith("🔊") || it.startsWith("🔇")) {
                        t.muted = !t.muted;
                        selectTrack(curTrack);
                    } else if (it.startsWith("🪄")) {
                        final boolean drum = t.type == Song.DRUM;
                        String[] names = drum ? FILL_NAMES_DRUM : FILL_NAMES_INST;
                        int cur = drum ? (t.fill == Song.FILL_PERC ? 1 : t.fill == Song.FILL_JANGGU ? 2 : 0) : Math.min(3, t.fill);
                        new AlertDialog.Builder(this).setTitle("자동 채우기 방식")
                                .setSingleChoiceItems(names, cur, (d2, w2) -> {
                                    t.fill = drum ? (w2 == 1 ? Song.FILL_PERC : w2 == 2 ? Song.FILL_JANGGU : Song.FILL_NONE) : w2;
                                    if (t.fill != Song.FILL_NONE) AutoComposer.fillTrack(song, ti);
                                    d2.dismiss();
                                    selectTrack(ti);
                                }).setNegativeButton("취소", null).show();
                    } else if (it.startsWith("🔄")) {
                        AutoComposer.fillTrack(song, ti);
                        roll.invalidate();
                        toast("다시 채웠어요.");
                    } else if (it.startsWith("📄")) {
                        if (song.tracks.length >= Song.MAX_TRACKS) { toast("트랙이 가득 찼어요."); return; }
                        Song.Track c = Song.newTrack(t.type == Song.MELODY ? Song.INST : t.type, uniqueName(t.name), t.instrument);
                        c.volume = t.volume;
                        c.fill = t.fill;
                        for (int r = 0; r < Math.min(t.rows, c.rows); r++) {
                            int rr = t.type == c.type ? r : c.rowOfPitch(t.pitchOfRow(r));
                            if (rr >= 0 && rr < c.rows) System.arraycopy(t.len[r], 0, c.len[rr], 0, Song.MAX_STEPS);
                        }
                        selectTrack(song.addTrack(c));
                    } else if (it.startsWith("🗑")) {
                        confirm("'" + t.name + "' 트랙을 삭제할까요?", () -> {
                            song.removeTrack(ti);
                            selectTrack(Math.min(curTrack, song.tracks.length - 1));
                        });
                    }
                }).show();
    }

    private void refreshTrackUi() {
        Song.Track tr = song.tracks[curTrack];
        suppressUi = true;
        instBox.setVisibility(tr.type == Song.DRUM ? View.GONE : View.VISIBLE);
        int ip = 0;
        for (int i = 0; i < instOrder.length; i++) if (instOrder[i] == tr.instrument) ip = i;
        instSpinner.setSelection(ip);
        volBar.setProgress(Math.round(tr.volume * 100));
        muteBtn.setText(tr.muted ? "🔇 음소거" : "🔊");
        lenSpinner.setEnabled(tr.type != Song.DRUM);
        handler.post(() -> suppressUi = false);
    }

    private void togglePlay() {
        if (engine.isPlaying()) { engine.stop(); updatePlayButton(); }
        else startPlayback();
    }

    /** 노래(보컬)가 켜져 있으면 먼저 준비한 뒤 재생 */
    private void startPlayback() {
        ensureVocal(() -> { engine.play(); updatePlayButton(); });
    }

    private void updatePlayButton() {
        boolean p = engine != null && engine.isPlaying();
        playBtn.setText(p ? "■ 정지" : "▶ 재생");
        playBtn.setBackground(round(p ? 0xFFD9484F : 0xFF2FB36E));
        if (!p) roll.setPlayStep(-1);
    }

    private void changeBpm(int d) {
        song.bpm = Math.max(40, Math.min(240, song.bpm + d));
        bpmText.setText("BPM " + song.bpm);
    }

    private void changeBars(int d) {
        int nb = Math.max(1, Math.min(Song.MAX_BARS, song.bars + d));
        if (nb == song.bars) return;
        if (nb < song.bars) {
            // 잘리는 음표 정리
            int limit = nb * Song.STEPS_PER_BAR;
            for (Song.Track t : song.tracks)
                for (int r = 0; r < t.rows; r++)
                    for (int s = 0; s < Song.MAX_STEPS; s++) {
                        if (s >= limit) t.len[r][s] = 0;
                        else if (t.len[r][s] > 0 && s + t.len[r][s] > limit) t.len[r][s] = limit - s;
                    }
        }
        song.bars = nb;
        if (d > 0) AutoComposer.fillExtraTracks(song); // 자동 채우기 트랙은 늘어난 마디까지
        barsText.setText(song.bars + "마디");
        roll.setSong(song);
    }

    @Override public void onPreview(int track, int row) {
        Song.Track t = song.tracks[track];
        if (t.type == Song.DRUM) engine.preview(Synth.makeDrum(row, t.volume));
        else engine.preview(Synth.makeNote(t.instrument, t.pitchOfRow(row), Synth.SR * 3 / 10,
                t.volume * (t.type == Song.BASS ? 0.32f : t.type == Song.INST ? 0.2f : 0.24f)));
    }

    @Override public void onEdited() { }

    // ================= 메뉴 =================

    private void showMenu(View anchor) {
        PopupMenu pm = new PopupMenu(this, anchor);
        String[] items = {"새 곡", "저장하기", "불러오기", "곡 이름 바꾸기", "자동작곡 (단조)",
                "WAV로 내보내기", "MIDI로 내보내기", "모든 트랙 지우기", "사용법", "🎤 오디오로 작곡하기",
                engine.isReferenceOn() ? "🔈 원본 오디오 같이 듣기: 끄기" : "🔈 원본 오디오 같이 듣기: 켜기",
                "🎙 노래(가사) 설정"};
        for (int i = 0; i < items.length; i++) pm.getMenu().add(0, i, i, items[i]);
        pm.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 0: confirm("새 곡을 만들까요?\n저장하지 않은 내용은 사라집니다.", this::newSong); break;
                case 1: saveDialog(); break;
                case 2: loadDialog(); break;
                case 3: renameDialog(); break;
                case 4: doAutoCompose(true); break;
                case 5: exportWav(); break;
                case 6: exportMidi(); break;
                case 7: confirm("모든 트랙의 음표를 지울까요?", () -> {
                    for (Song.Track t : song.tracks) t.clear();
                    roll.invalidate();
                }); break;
                case 8: showHelp(); break;
                case 9: pickAudio(); break;
                case 11: lyricsDialog(); break;
                case 10:
                    if (!engine.hasReference()) { toast("먼저 🎤 오디오로 작곡을 해 주세요."); break; }
                    engine.setReferenceOn(!engine.isReferenceOn());
                    toast(engine.isReferenceOn() ? "원본 오디오를 같이 재생해요 (비교용)" : "원본 오디오 끄기");
                    break;
            }
            return true;
        });
        pm.show();
    }

    private void confirm(String msg, Runnable ok) {
        new AlertDialog.Builder(this).setMessage(msg)
                .setPositiveButton("확인", (d, w) -> ok.run())
                .setNegativeButton("취소", null).show();
    }

    private void confirmClearTrack() {
        confirm(song.tracks[curTrack].name + " 트랙의 음표를 모두 지울까요?", () -> {
            song.tracks[curTrack].clear();
            roll.invalidate();
        });
    }

    private void newSong() {
        engine.stop();
        engine.setReferenceOn(false);
        updatePlayButton();
        song = new Song();
        refreshAll();
    }

    private void autoCompose() {
        boolean empty = true;
        for (Song.Track t : song.tracks) if (!t.isEmpty()) empty = false;
        if (empty) doAutoCompose(false);
        else confirm("지금 곡을 지우고 새로 자동작곡할까요?", () -> doAutoCompose(false));
    }

    private void doAutoCompose(boolean minor) {
        engine.setReferenceOn(false);
        String info = AutoComposer.compose(song, new Random(), minor);
        refreshAll();
        Toast.makeText(this, "🎶 " + info, Toast.LENGTH_LONG).show();
        if (!engine.isPlaying()) startPlayback();
    }

    private void bpmDialog() {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setText(String.valueOf(song.bpm));
        new AlertDialog.Builder(this).setTitle("빠르기 (BPM 40~240)").setView(e)
                .setPositiveButton("확인", (d, w) -> {
                    try { song.bpm = Math.max(40, Math.min(240, Integer.parseInt(e.getText().toString()))); }
                    catch (Exception ignored) { }
                    bpmText.setText("BPM " + song.bpm);
                }).setNegativeButton("취소", null).show();
    }

    private void renameDialog() {
        EditText e = new EditText(this);
        e.setText(song.name);
        e.setSelectAllOnFocus(true);
        new AlertDialog.Builder(this).setTitle("곡 이름").setView(e)
                .setPositiveButton("확인", (d, w) -> {
                    String n = e.getText().toString().trim();
                    if (!n.isEmpty()) song.name = n;
                    titleText.setText("🎵 " + song.name);
                }).setNegativeButton("취소", null).show();
    }

    private void showHelp() {
        new AlertDialog.Builder(this).setTitle("🎵 한글 작곡실 사용법")
                .setMessage("• 위쪽 탭에서 멜로디 / 베이스 / 드럼 트랙을 고르세요.\n"
                        + "• [＋ 악기 추가]로 피아노·스트링·기타·브라스·합창·가야금·장구 등 트랙을 최대 10개까지 더할 수 있어요. 멜로디 코드에 맞춰 자동으로 채워 줘요.\n"
                        + "• 트랙 탭을 길게 누르면 이름 바꾸기·다시 채우기·복제·삭제 메뉴가 나와요.\n"
                        + "• 악기는 31종(건반·현·관악기·벨·신스·합창·국악기), 드럼은 16종(장구·북 포함)이에요.\n"
                        + "• 격자 칸을 누르면 음표가 생기고, 다시 누르면 지워집니다.\n"
                        + "• '음 길이'로 새로 찍을 음표의 길이를 정합니다.\n"
                        + "• 왼쪽 건반을 누르면 그 음을 미리 들을 수 있어요.\n"
                        + "• 손가락으로 끌어서 이동, 두 손가락으로 확대/축소합니다.\n"
                        + "• 🎲 자동작곡: 코드 진행에 맞춰 곡을 자동으로 만들어 줍니다.\n"
                        + "• 🎤 오디오로 작곡: 노래·허밍·악기 연주 파일을 고르면 그 음을 찾아 멜로디로 옮기고, 반주도 붙여 줍니다. 원본과 같이 들으며 비교할 수 있어요.\n"
                        + "• 🎙 노래(가사): 가사를 쓰면 휴대폰의 한국어 TTS 목소리가 멜로디에 맞춰 노래해요. 한 글자 = 음표 하나, '-'는 앞 글자 늘이기.\n"
                        + "• ☰ 메뉴에서 저장/불러오기, WAV·MIDI 내보내기를 할 수 있어요.\n"
                        + "• 한 칸 = 16분음표, 굵은 세로줄 = 마디 구분입니다.\n\n"
                        + "광고·결제 없이 완전 무료이며, 인터넷 없이 동작합니다.")
                .setPositiveButton("시작하기", null).show();
    }

    // ================= 저장 / 불러오기 =================

    private File songsDir() {
        File d = new File(getFilesDir(), "songs");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static String safeName(String n) {
        String s = n.replaceAll("[\\\\/:*?\"<>|\\n\\r]", "_").trim();
        return s.isEmpty() ? "노래" : s;
    }

    private void writeSong(File f) throws Exception {
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(song.toJson().toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private Song readSong(File f) throws Exception {
        byte[] data = new byte[(int) f.length()];
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            int off = 0;
            while (off < data.length) {
                int r = in.read(data, off, data.length - off);
                if (r < 0) break;
                off += r;
            }
        }
        return Song.fromJson(new JSONObject(new String(data, StandardCharsets.UTF_8)));
    }

    private void saveDialog() {
        EditText e = new EditText(this);
        e.setText(song.name);
        e.setSelectAllOnFocus(true);
        new AlertDialog.Builder(this).setTitle("저장할 이름").setView(e)
                .setPositiveButton("저장", (d, w) -> {
                    String n = e.getText().toString().trim();
                    if (n.isEmpty()) n = song.name;
                    song.name = n;
                    titleText.setText("🎵 " + song.name);
                    try {
                        writeSong(new File(songsDir(), safeName(n) + ".json"));
                        toast("저장했어요: " + n);
                    } catch (Exception ex) {
                        toast("저장 실패: " + ex.getMessage());
                    }
                }).setNegativeButton("취소", null).show();
    }

    private void loadDialog() {
        File[] files = songsDir().listFiles((dir, name) -> name.endsWith(".json"));
        if (files == null || files.length == 0) { toast("저장된 곡이 없어요."); return; }
        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        String[] names = new String[files.length];
        for (int i = 0; i < files.length; i++) names[i] = files[i].getName().replaceAll("\\.json$", "");
        new AlertDialog.Builder(this).setTitle("불러오기")
                .setItems(names, (d, which) -> {
                    File f = files[which];
                    new AlertDialog.Builder(this).setTitle(names[which])
                            .setItems(new String[]{"열기", "삭제"}, (d2, w2) -> {
                                if (w2 == 0) {
                                    try {
                                        engine.stop();
                                        updatePlayButton();
                                        song = readSong(f);
                                        engine.setReferenceOn(false);
                                        refreshAll();
                                        toast("불러왔어요: " + song.name);
                                    } catch (Exception ex) { toast("불러오기 실패"); }
                                } else {
                                    confirm("'" + names[which] + "'을(를) 삭제할까요?", () -> {
                                        if (f.delete()) toast("삭제했어요.");
                                    });
                                }
                            }).show();
                }).setNegativeButton("닫기", null).show();
    }

    private void autosave() {
        try { writeSong(new File(getFilesDir(), "autosave.json")); } catch (Exception ignored) { }
    }

    private void loadAutosave() {
        File f = new File(getFilesDir(), "autosave.json");
        if (f.exists()) {
            try { song = readSong(f); } catch (Exception ignored) { song = new Song(); }
        }
    }

    // ================= 내보내기 =================

    private void exportWav() {
        ensureVocal(this::exportWavNow);
    }

    private void exportWavNow() {
        toast("WAV 파일을 만드는 중...");
        final Song snapshot;
        try { snapshot = Song.fromJson(song.toJson()); } catch (Exception e) { return; }
        final float[] voc = song.vocalOn ? vocalBuf : null;
        final float vg = song.vocalVolume;
        new Thread(() -> {
            byte[] data = FileExport.wav(Synth.renderSong(snapshot, 2, voc, vg));
            handler.post(() -> saveToMusic(safeName(snapshot.name) + ".wav", "audio/wav", data));
        }).start();
    }

    private void exportMidi() {
        saveToMusic(safeName(song.name) + ".mid", "audio/midi", FileExport.midi(song));
    }

    private void saveToMusic(String fileName, String mime, byte[] data) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/한글작곡실");
                Uri uri = getContentResolver().insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) uri = getContentResolver().insert(MediaStore.Files.getContentUri("external"), cv);
                if (uri == null) throw new Exception("저장 위치를 만들 수 없음");
                try (OutputStream o = getContentResolver().openOutputStream(uri)) { o.write(data); }
                final Uri shareUri = uri;
                new AlertDialog.Builder(this).setTitle("내보내기 완료")
                        .setMessage("음악/한글작곡실/" + fileName + " 에 저장했어요.")
                        .setPositiveButton("공유하기", (d, w) -> {
                            Intent i = new Intent(Intent.ACTION_SEND);
                            i.setType(mime);
                            i.putExtra(Intent.EXTRA_STREAM, shareUri);
                            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            startActivity(Intent.createChooser(i, "공유하기"));
                        })
                        .setNegativeButton("닫기", null).show();
            } else {
                File dir = new File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "");
                if (!dir.exists()) dir.mkdirs();
                File f = new File(dir, fileName);
                try (FileOutputStream o = new FileOutputStream(f)) { o.write(data); }
                new AlertDialog.Builder(this).setTitle("내보내기 완료")
                        .setMessage(f.getAbsolutePath() + " 에 저장했어요.")
                        .setPositiveButton("확인", null).show();
            }
        } catch (Exception e) {
            toast("내보내기 실패: " + e.getMessage());
        }
    }

    // ================= 오디오 → 작곡 =================

    private static final int REQ_AUDIO = 41;
    private static final int MAX_AUDIO_SEC = 90;
    private float[] lastAudio;

    private void pickAudio() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("audio/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "video/mp4", "application/ogg"});
        try {
            startActivityForResult(i, REQ_AUDIO);
        } catch (Exception e) {
            Intent g = new Intent(Intent.ACTION_GET_CONTENT);
            g.addCategory(Intent.CATEGORY_OPENABLE);
            g.setType("audio/*");
            try { startActivityForResult(g, REQ_AUDIO); } catch (Exception e2) { toast("파일 선택기를 열 수 없어요."); }
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_AUDIO || res != RESULT_OK || data == null || data.getData() == null) return;
        transcribe(data.getData());
    }

    private String displayName(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null) return n.replaceAll("\\.[A-Za-z0-9]{1,5}$", "");
            }
        } catch (Exception ignored) { }
        return "오디오 작곡";
    }

    private void transcribe(Uri uri) {
        engine.stop();
        updatePlayButton();
        final String name = displayName(uri);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(px(24), px(16), px(24), px(8));
        final TextView msg = new TextView(this);
        msg.setText("오디오 파일을 읽는 중...");
        msg.setTextColor(Color.WHITE);
        box.addView(msg);
        final android.widget.ProgressBar bar =
                new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        box.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(24)));
        final AlertDialog dlg = new AlertDialog.Builder(this).setTitle("🎤 음 분석 중").setView(box)
                .setCancelable(false).show();
        new Thread(() -> {
            try {
                AudioDecoder.Decoded d = AudioDecoder.decode(this, uri, MAX_AUDIO_SEC);
                if (d.samples.length < d.sampleRate / 2) throw new Exception("오디오가 너무 짧아요");
                handler.post(() -> { msg.setText("음 높이를 찾는 중..."); bar.setProgress(5); });
                float[] x = Transcriber.resample(d.samples, d.sampleRate);
                final Transcriber.Result r = Transcriber.analyze(x, pc ->
                        handler.post(() -> bar.setProgress(5 + pc * 95 / 100)));
                handler.post(() -> {
                    dlg.dismiss();
                    lastAudio = x;
                    showTranscribeResult(r, name, d.truncated);
                });
            } catch (Throwable e) {
                handler.post(() -> {
                    dlg.dismiss();
                    new AlertDialog.Builder(this).setTitle("분석 실패")
                            .setMessage("이 파일을 읽지 못했어요.\n(" + e.getMessage() + ")\n\nmp3, m4a, wav 같은 일반 오디오 파일을 사용해 주세요.")
                            .setPositiveButton("확인", null).show();
                });
            }
        }).start();
    }

    private void showTranscribeResult(Transcriber.Result r, String name, boolean truncated) {
        if (r.notes.isEmpty()) {
            new AlertDialog.Builder(this).setTitle("음을 찾지 못했어요")
                    .setMessage("목소리나 악기 하나로 또렷하게 부르거나 연주한 파일일수록 잘 인식돼요.\n"
                            + "반주가 크게 섞인 노래나 잡음이 많은 녹음은 인식이 어려울 수 있어요.")
                    .setPositiveButton("확인", null).show();
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(px(24), px(12), px(24), 0);
        TextView info = new TextView(this);
        info.setTextColor(Color.WHITE);
        info.setTextSize(15);
        info.setText("찾은 음표: " + r.notes.size() + "개\n"
                + "추정 조성: " + AutoComposer.keyName(r.key, r.minor) + "\n"
                + String.format(java.util.Locale.KOREA, "길이: %.1f초", r.seconds)
                + (Math.abs(r.tuningCents) >= 10 ? String.format(java.util.Locale.KOREA,
                    "\n음정 보정: %+.0f센트 (전체적으로 %s 불러서 맞췄어요)", -r.tuningCents,
                    r.tuningCents < 0 ? "조금 낮게" : "조금 높게") : "")
                + (truncated ? "\n(앞부분 " + MAX_AUDIO_SEC + "초만 분석했어요)" : ""));
        box.addView(info);
        TextView bl = new TextView(this);
        bl.setText("\n빠르기 (BPM, 자동 추정값 - 직접 고칠 수 있어요)");
        bl.setTextColor(0xFFB8B8D8);
        box.addView(bl);
        final EditText bpmEdit = new EditText(this);
        bpmEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        bpmEdit.setText(String.valueOf((int) r.bpm));
        box.addView(bpmEdit);
        final android.widget.CheckBox acc = new android.widget.CheckBox(this);
        acc.setText("멜로디에 맞는 베이스·드럼 반주 자동 생성");
        acc.setChecked(true);
        box.addView(acc);
        final android.widget.CheckBox snapBox = new android.widget.CheckBox(this);
        snapBox.setText("음계에 맞춰 다듬기 (음정이 불안한 노래용)");
        snapBox.setChecked(false);
        box.addView(snapBox);
        final android.widget.CheckBox refBox = new android.widget.CheckBox(this);
        refBox.setText("원본 오디오도 같이 듣기 (음 비교용)");
        refBox.setChecked(true);
        box.addView(refBox);
        new AlertDialog.Builder(this).setTitle("🎶 분석 완료").setView(box)
                .setPositiveButton("이 음으로 작곡하기", (dd, w) -> {
                    int bpm = (int) r.bpm;
                    try { bpm = Integer.parseInt(bpmEdit.getText().toString().trim()); } catch (Exception ignored) { }
                    bpm = Math.max(40, Math.min(240, bpm));
                    Song ns = new Song();
                    ns.name = name;
                    int count = Transcriber.applyToSong(ns, r, bpm, false, snapBox.isChecked());
                    // 추가해 둔 악기 트랙은 그대로 가져와서 새 멜로디에 맞춰 다시 채움
                    for (int ti = Song.BASE_TRACKS; ti < song.tracks.length; ti++) {
                        Song.Track ot = song.tracks[ti];
                        Song.Track nt = Song.newTrack(ot.type, ot.name, ot.instrument);
                        nt.fill = ot.fill; nt.volume = ot.volume; nt.muted = ot.muted;
                        ns.addTrack(nt);
                    }
                    if (!acc.isChecked()) AutoComposer.fillExtraTracks(ns);
                    engine.setReference(lastAudio, r.songStartSec);
                    engine.setReferenceOn(refBox.isChecked());
                    String chords = acc.isChecked() ? AutoComposer.accompany(ns, r.key, r.minor) : null;
                    song = ns;
                    curTrack = Song.MELODY;
                    refreshAll();
                    String t = "멜로디 " + count + "음 · " + ns.bars + "마디";
                    if (chords != null) t += "\n코드: " + chords;
                    if (refBox.isChecked()) t += "\n원본과 같이 재생 중 · ☰ 메뉴에서 끌 수 있어요";
                    Toast.makeText(this, "🎶 " + t, Toast.LENGTH_LONG).show();
                    startPlayback();
                })
                .setNegativeButton("취소", null).show();
    }

    // ================= 노래 (가사 → TTS → 멜로디에 맞춘 노래) =================

    private TtsBank ttsBank;
    private float[] vocalBuf;
    private String vocalSig;
    private static final String[] OCTAVE_NAMES = {"한 옥타브 낮게", "멜로디 그대로", "한 옥타브 높게"};

    private TtsBank tts() {
        if (ttsBank == null) ttsBank = new TtsBank(this);
        return ttsBank;
    }

    private String vocalSignature() {
        StringBuilder b = new StringBuilder();
        for (int[] n : VocalSynth.vocalNotes(song)) b.append(n[0]).append(',').append(n[1]).append(',').append(n[2]).append(';');
        b.append(song.lyrics).append('|').append(song.bpm).append('|').append(song.vocalOctave).append('|').append(song.vocalVoice);
        return b.toString();
    }

    /** 노래가 켜져 있으면 보컬을 (필요할 때만) 새로 만든 뒤 then 실행 */
    private void ensureVocal(Runnable then) {
        if (!song.vocalOn || song.lyrics == null || song.lyrics.trim().isEmpty()
                || VocalSynth.vocalNotes(song).isEmpty()) {
            engine.setVocal(null, 0);
            then.run();
            return;
        }
        final String sig = vocalSignature();
        if (vocalBuf != null && sig.equals(vocalSig)) {
            engine.setVocal(vocalBuf, song.vocalVolume);
            then.run();
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(px(24), px(16), px(24), px(8));
        final TextView msg = new TextView(this);
        msg.setTextColor(Color.WHITE);
        msg.setText("목소리를 준비하는 중...");
        box.addView(msg);
        final android.widget.ProgressBar bar =
                new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        box.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(24)));
        final AlertDialog dlg = new AlertDialog.Builder(this).setTitle("🎙 노래 만드는 중").setView(box)
                .setCancelable(false).show();
        final Song snap;
        try { snap = Song.fromJson(song.toJson()); } catch (Exception e) { dlg.dismiss(); then.run(); return; }
        final TtsBank bank = tts();
        bank.setVoice(snap.vocalVoice);
        new Thread(() -> {
            try {
                String err = bank.prepare();
                if (err != null) {
                    handler.post(() -> { dlg.dismiss(); ttsProblem(err); });
                    return;
                }
                java.util.List<String> syl = VocalSynth.splitLyrics(snap.lyrics);
                java.util.Set<String> uniq = new java.util.LinkedHashSet<>(syl);
                uniq.add("라");
                java.util.Map<String, VocalSynth.Unit> units = bank.get(uniq, (d, t) -> handler.post(() -> {
                    msg.setText("가사 소리 만드는 중... (" + d + "/" + t + ")");
                    bar.setProgress(t == 0 ? 80 : d * 80 / t);
                }));
                if (units.isEmpty()) {
                    handler.post(() -> { dlg.dismiss(); ttsProblem("TTS가 소리를 만들지 못했어요."); });
                    return;
                }
                handler.post(() -> { msg.setText("멜로디에 맞추는 중..."); bar.setProgress(85); });
                float[] v = VocalSynth.render(snap, syl, units, snap.vocalOctave, "라");
                float pk = 1e-6f;
                for (float x : v) pk = Math.max(pk, Math.abs(x));
                float g = 0.55f / pk;
                for (int i = 0; i < v.length; i++) v[i] *= g;
                handler.post(() -> {
                    dlg.dismiss();
                    vocalBuf = v;
                    vocalSig = sig;
                    engine.setVocal(v, song.vocalVolume);
                    then.run();
                });
            } catch (Throwable e) {
                handler.post(() -> { dlg.dismiss(); ttsProblem("노래를 만들지 못했어요: " + e.getMessage()); });
            }
        }).start();
    }

    private void ttsProblem(String msg) {
        new AlertDialog.Builder(this).setTitle("노래 목소리 문제")
                .setMessage(msg + "\n\n휴대폰 설정 → 일반/접근성 → 텍스트 음성 변환(TTS)에서 "
                        + "Google 음성 인식 및 합성(또는 삼성 TTS)을 선택하고 한국어 음성 데이터를 설치해 주세요.")
                .setPositiveButton("음성 데이터 설치", (d, w) -> {
                    try {
                        startActivity(new Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA));
                    } catch (Exception e) {
                        try { startActivity(new Intent("com.android.settings.TTS_SETTINGS")); }
                        catch (Exception e2) { toast("설정을 열 수 없어요."); }
                    }
                })
                .setNegativeButton("닫기", null).show();
    }

    private void lyricsDialog() {
        final int noteCount = VocalSynth.vocalNotes(song).size();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(px(20), px(8), px(20), 0);
        final TextView info = new TextView(this);
        info.setTextColor(0xFFFFD27A);
        box.addView(info);
        final EditText edit = new EditText(this);
        edit.setMinLines(3);
        edit.setMaxLines(8);
        edit.setGravity(Gravity.TOP);
        edit.setHint("예) 반짝 반짝 작은 별 아름답게 비치네");
        edit.setText(song.lyrics);
        box.addView(edit);
        final Runnable updateInfo = () -> {
            int n = VocalSynth.splitLyrics(edit.getText().toString()).size();
            String t = "멜로디 음표 " + noteCount + "개 · 가사 " + n + "음절";
            if (noteCount == 0) t = "멜로디 트랙에 음표가 없어요. 먼저 음표를 찍거나 🎲/🎤로 곡을 만들어 주세요.";
            else if (n < noteCount) t += "\n(남는 " + (noteCount - n) + "음은 '라'로 불러요)";
            else if (n > noteCount) t += "\n(넘치는 " + (n - noteCount) + "음절은 부르지 않아요)";
            info.setText(t);
        };
        updateInfo.run();
        edit.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) { }
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) { }
            @Override public void afterTextChanged(android.text.Editable e) { updateInfo.run(); }
        });
        TextView help = label("한 글자 = 음표 하나 · '-' 는 앞 글자 늘이기 · 피아노 롤의 음표 위에 가사가 표시돼요");
        help.setPadding(0, px(2), 0, px(8));
        box.addView(help);

        LinearLayout r1 = new LinearLayout(this);
        r1.setGravity(Gravity.CENTER_VERTICAL);
        r1.addView(label("목소리"));
        final Spinner voiceSp = new Spinner(this);
        final java.util.List<String> voiceNames = new java.util.ArrayList<>();
        final ArrayAdapter<String> va = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item,
                new java.util.ArrayList<>(java.util.Collections.singletonList("기본 목소리")));
        va.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        voiceSp.setAdapter(va);
        r1.addView(voiceSp);
        box.addView(r1);
        final TtsBank bank = tts();
        new Thread(() -> {
            try {
                if (bank.prepare() != null) return;
                java.util.List<String> vs = bank.koreanVoices();
                handler.post(() -> {
                    voiceNames.clear();
                    voiceNames.addAll(vs);
                    va.clear();
                    va.add("기본 목소리");
                    int sel = 0;
                    for (int i = 0; i < vs.size(); i++) {
                        va.add("목소리 " + (i + 1) + " (" + vs.get(i).replace("ko-kr-x-", "").replace("-local", "").replace("-network", " 온라인") + ")");
                        if (vs.get(i).equals(song.vocalVoice)) sel = i + 1;
                    }
                    va.notifyDataSetChanged();
                    voiceSp.setSelection(sel);
                });
            } catch (Exception ignored) { }
        }).start();

        LinearLayout r2 = new LinearLayout(this);
        r2.setGravity(Gravity.CENTER_VERTICAL);
        r2.addView(label("높이"));
        final Spinner octSp = new Spinner(this);
        octSp.setAdapter(adapter(OCTAVE_NAMES));
        octSp.setSelection(Math.max(0, Math.min(2, song.vocalOctave + 1)));
        r2.addView(octSp);
        box.addView(r2);

        LinearLayout r3 = new LinearLayout(this);
        r3.setGravity(Gravity.CENTER_VERTICAL);
        r3.addView(label("노래 볼륨"));
        final SeekBar vol = new SeekBar(this);
        vol.setMax(100);
        vol.setProgress(Math.round(song.vocalVolume * 100 / 1.5f));
        r3.addView(vol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        box.addView(r3);

        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box);
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("🎙 가사로 노래하기").setView(sv)
                .setPositiveButton("노래 부르기", (d, w) -> {
                    song.lyrics = edit.getText().toString();
                    song.vocalOctave = octSp.getSelectedItemPosition() - 1;
                    int vi = voiceSp.getSelectedItemPosition();
                    song.vocalVoice = vi > 0 && vi - 1 < voiceNames.size() ? voiceNames.get(vi - 1) : null;
                    song.vocalVolume = vol.getProgress() / 100f * 1.5f;
                    song.vocalOn = !song.lyrics.trim().isEmpty();
                    roll.invalidate();
                    if (noteCount == 0) { toast("멜로디 음표가 없어요."); return; }
                    engine.stop();
                    updatePlayButton();
                    startPlayback();
                })
                .setNegativeButton("취소", null);
        if (song.vocalOn) b.setNeutralButton("노래 끄기", (d, w) -> {
            song.vocalOn = false;
            engine.setVocal(null, 0);
            toast("노래를 껐어요 (가사는 남아 있어요)");
        });
        b.show();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
