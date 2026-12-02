package com.hangul.composer;

import android.content.Context;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import java.io.File;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** 휴대폰에 설치된 한국어 TTS로 음절 소리를 만들고, 노래 합성용으로 분석해 보관 */
public class TtsBank {
    private TextToSpeech tts;
    private volatile int initStatus = 1; // 1: 진행중, 0: 성공, -1: 실패
    private final CountDownLatch initLatch = new CountDownLatch(1);
    private final Map<String, VocalSynth.Unit> cache = new HashMap<>();
    private final Map<String, CountDownLatch> pending = new ConcurrentHashMap<>();
    private final File dir;
    private String voiceName = null;

    public TtsBank(Context ctx) {
        dir = new File(ctx.getCacheDir(), "tts");
        dir.mkdirs();
        tts = new TextToSpeech(ctx.getApplicationContext(), status -> {
            initStatus = status == TextToSpeech.SUCCESS ? 0 : -1;
            initLatch.countDown();
        });
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { }
            @Override public void onDone(String id) { release(id); }
            @Override public void onError(String id) { release(id); }
            @Override public void onError(String id, int code) { release(id); }
        });
    }

    private void release(String id) {
        CountDownLatch l = pending.remove(id);
        if (l != null) l.countDown();
    }

    /** 초기화를 기다리고 한국어를 설정. 문제가 있으면 사용자에게 보여줄 메시지, 없으면 null. (백그라운드 스레드에서 호출) */
    public String prepare() throws InterruptedException {
        if (!initLatch.await(8, TimeUnit.SECONDS)) return "TTS 엔진이 응답하지 않아요.";
        if (initStatus != 0) return "이 휴대폰에서 TTS(음성 합성) 엔진을 찾을 수 없어요.";
        int r = tts.setLanguage(Locale.KOREAN);
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED)
            return "한국어 음성 데이터가 없어요.";
        if (voiceName != null) applyVoice();
        tts.setSpeechRate(0.8f);
        tts.setPitch(1.0f);
        return null;
    }

    public boolean isReady() { return initStatus == 0; }

    /** 한국어 목소리 목록 (오프라인 목소리 우선) */
    public List<String> koreanVoices() {
        List<String> out = new ArrayList<>();
        try {
            java.util.Set<Voice> vs = tts.getVoices();
            if (vs == null) return out;
            List<Voice> off = new ArrayList<>(), on = new ArrayList<>();
            for (Voice v : vs) {
                if (v.getLocale() == null || !"ko".equals(v.getLocale().getLanguage())) continue;
                if (v.getFeatures() != null && v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) continue;
                (v.isNetworkConnectionRequired() ? on : off).add(v);
            }
            for (Voice v : off) out.add(v.getName());
            for (Voice v : on) out.add(v.getName());
        } catch (Exception ignored) { }
        return out;
    }

    public void setVoice(String name) {
        voiceName = name;
        if (isReady()) applyVoice();
    }

    public String getVoice() { return voiceName; }

    private void applyVoice() {
        try {
            for (Voice v : tts.getVoices()) if (v.getName().equals(voiceName)) { tts.setVoice(v); return; }
        } catch (Exception ignored) { }
    }

    public interface Progress { void update(int done, int total); }

    /** 필요한 음절을 모두 준비해서 반환 (백그라운드 스레드). */
    public Map<String, VocalSynth.Unit> get(Collection<String> syllables, Progress p) throws Exception {
        Map<String, VocalSynth.Unit> out = new HashMap<>();
        List<String> need = new ArrayList<>();
        String vk = (voiceName == null ? "기본" : voiceName) + "|";
        for (String s : syllables) {
            if (s == null || "-".equals(s) || out.containsKey(s)) continue;
            VocalSynth.Unit u = cache.get(vk + s);
            if (u != null) out.put(s, u); else if (!need.contains(s)) need.add(s);
        }
        int done = 0;
        for (String s : need) {
            if (p != null) p.update(done, need.size());
            File f = new File(dir, "s" + Math.abs((vk + s).hashCode()) + "_" + done + ".wav");
            String id = "syl" + System.nanoTime();
            CountDownLatch l = new CountDownLatch(1);
            pending.put(id, l);
            int r = tts.synthesizeToFile(s, null, f, id);
            if (r != TextToSpeech.SUCCESS) { pending.remove(id); done++; continue; }
            l.await(10, TimeUnit.SECONDS);
            try {
                float[][] pcm = new float[1][];
                int sr = readWav(f, pcm);
                if (pcm[0] != null && pcm[0].length > sr / 20) {
                    VocalSynth.Unit u = VocalSynth.analyze(pcm[0], sr);
                    cache.put(vk + s, u);
                    out.put(s, u);
                }
            } catch (Exception ignored) { }
            f.delete();
            done++;
        }
        if (p != null) p.update(need.size(), need.size());
        return out;
    }

    public void shutdown() {
        try { tts.shutdown(); } catch (Exception ignored) { }
    }

    /** WAV(PCM 16/8비트·float) 읽기 → 모노. 반환: 샘플레이트 */
    static int readWav(File f, float[][] out) throws Exception {
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int o = 0;
            while (o < b.length) { int r = in.read(b, o, b.length - o); if (r < 0) break; o += r; }
        }
        ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        if (b.length < 44 || bb.getInt(0) != 0x46464952 /* RIFF */) throw new Exception("WAV 아님");
        int pos = 12, fmt = 1, ch = 1, sr = 22050, bits = 16;
        int dataPos = -1, dataLen = 0;
        while (pos + 8 <= b.length) {
            int id = bb.getInt(pos), len = bb.getInt(pos + 4);
            if (id == 0x20746d66) { // "fmt "
                fmt = bb.getShort(pos + 8) & 0xFFFF;
                ch = bb.getShort(pos + 10) & 0xFFFF;
                sr = bb.getInt(pos + 12);
                bits = bb.getShort(pos + 22) & 0xFFFF;
                if (fmt == 0xFFFE && len >= 26) fmt = bb.getShort(pos + 32) & 0xFFFF; // WAVE_FORMAT_EXTENSIBLE
            } else if (id == 0x61746164) { // "data"
                dataPos = pos + 8;
                dataLen = (len <= 0 || dataPos + len > b.length) ? b.length - dataPos : len;
                break;
            }
            if (len < 0) break;
            pos += 8 + len + (len & 1);
        }
        if (dataPos < 0) throw new Exception("data 없음");
        if (ch < 1) ch = 1;
        int bps = bits / 8;
        int frames = dataLen / (bps * ch);
        float[] x = new float[frames];
        for (int i = 0; i < frames; i++) {
            float acc = 0;
            for (int c = 0; c < ch; c++) {
                int p = dataPos + (i * ch + c) * bps;
                if (fmt == 3 && bits == 32) acc += bb.getFloat(p);
                else if (bits == 16) acc += bb.getShort(p) / 32768f;
                else if (bits == 8) acc += ((b[p] & 0xFF) - 128) / 128f;
                else if (bits == 32) acc += bb.getInt(p) / 2147483648f;
                else if (bits == 24) acc += ((b[p] & 0xFF) | ((b[p + 1] & 0xFF) << 8) | (b[p + 2] << 16)) / 8388608f;
            }
            x[i] = acc / ch;
        }
        out[0] = x;
        return sr;
    }
}
