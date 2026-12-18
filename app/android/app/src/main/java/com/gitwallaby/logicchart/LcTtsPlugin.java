package com.gitwallaby.logicchart;

import android.media.AudioAttributes;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 端末(Android 本体)の読み上げでカードを読むための橋(g202612181550 (2))。
 * アプリの中の画面(WebView)の読み上げは音が出ないことがあるので、Android 本体の TextToSpeech を直接使う。
 * status() → {ready, ja, failed} / speak({text, rate, id, flush}) / stop() / イベント tts{kind: start|done|error, id}
 * 声そのものは端末に入っているもの(設定→テキスト読み上げ)を使う。秘密の値はここに入れない。
 */
@CapacitorPlugin(name = "LcTts")
public class LcTtsPlugin extends Plugin {
    private TextToSpeech tts;
    private boolean ready = false;
    private boolean failed = false;
    private int langState = TextToSpeech.LANG_NOT_SUPPORTED;
    private final List<Runnable> waiting = new ArrayList<Runnable>();

    private synchronized void ensure() {
        if (tts != null) return;
        tts = new TextToSpeech(getContext().getApplicationContext(), new TextToSpeech.OnInitListener() {
            @Override
            public void onInit(int status) {
                if (status != TextToSpeech.SUCCESS) {
                    failed = true;
                    flushWaiting();
                    return;
                }
                try {
                    langState = tts.setLanguage(Locale.JAPAN);
                } catch (Exception e) {
                    langState = TextToSpeech.LANG_NOT_SUPPORTED;
                }
                try {
                    tts.setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build());
                } catch (Exception e) {
                    // 設定できなくても読み上げは続ける
                }
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override
                    public void onStart(String utteranceId) {
                        emit("start", utteranceId);
                    }

                    @Override
                    public void onDone(String utteranceId) {
                        emit("done", utteranceId);
                    }

                    @Override
                    public void onError(String utteranceId) {
                        emit("error", utteranceId);
                    }
                });
                ready = true;
                flushWaiting();
            }
        });
    }

    private synchronized void flushWaiting() {
        List<Runnable> L = new ArrayList<Runnable>(waiting);
        waiting.clear();
        for (Runnable r : L) {
            try {
                r.run();
            } catch (Exception e) {
                // 1件の失敗で残りを止めない
            }
        }
    }

    private synchronized void whenReady(Runnable r) {
        ensure();
        if (ready || failed) r.run();
        else waiting.add(r);
    }

    private void emit(String kind, String id) {
        JSObject o = new JSObject();
        o.put("kind", kind);
        o.put("id", id == null ? "" : id);
        notifyListeners("tts", o);
    }

    @PluginMethod
    public void status(final PluginCall call) {
        whenReady(new Runnable() {
            @Override
            public void run() {
                JSObject o = new JSObject();
                o.put("ready", ready);
                o.put("failed", failed);
                o.put("ja", ready && langState >= TextToSpeech.LANG_AVAILABLE);
                call.resolve(o);
            }
        });
    }

    @PluginMethod
    public void speak(final PluginCall call) {
        final String text = call.getString("text", "");
        final String id = call.getString("id", "u");
        final float rate = call.getFloat("rate", 1.0f);
        final boolean flush = call.getBoolean("flush", false);
        whenReady(new Runnable() {
            @Override
            public void run() {
                if (!ready) {
                    call.reject("端末の読み上げを始められませんでした");
                    return;
                }
                try {
                    String t = text == null ? "" : text;
                    if (t.length() > 3900) t = t.substring(0, 3900);
                    tts.setSpeechRate(rate > 0 ? rate : 1.0f);
                    int r = tts.speak(t, flush ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, null, id);
                    if (r == TextToSpeech.SUCCESS) call.resolve();
                    else call.reject("読み上げを受け付けませんでした");
                } catch (Exception e) {
                    call.reject("読み上げに失敗しました: " + e.getMessage());
                }
            }
        });
    }

    /**
     * 無音の読み上げ(g202612181739 ⓪)。「考える時間」の秒数を、画面を消していても Android 本体の側で数えるために使う。
     * silence({ms, id}) → 前の読み上げが終わったあとに、ms ミリ秒の無音を入れる。始まり・終わりは tts イベント(id)で知らせる。
     */
    @PluginMethod
    public void silence(final PluginCall call) {
        Integer msObj = call.getInt("ms", 0);
        final long ms = Math.max(0, Math.min(msObj == null ? 0 : msObj.intValue(), 600000));
        final String id = call.getString("id", "s");
        whenReady(new Runnable() {
            @Override
            public void run() {
                if (!ready) {
                    call.reject("端末の読み上げを始められませんでした");
                    return;
                }
                try {
                    int r = tts.playSilentUtterance(ms, TextToSpeech.QUEUE_ADD, id);
                    if (r == TextToSpeech.SUCCESS) call.resolve();
                    else call.reject("無音を受け付けませんでした");
                } catch (Exception e) {
                    call.reject("無音の待ちに失敗しました: " + e.getMessage());
                }
            }
        });
    }

    @PluginMethod
    public void stop(PluginCall call) {
        try {
            if (tts != null && ready) tts.stop();
        } catch (Exception e) {
            // 止められなくても続ける
        }
        call.resolve();
    }

    @Override
    protected void handleOnDestroy() {
        try {
            if (tts != null) {
                tts.stop();
                tts.shutdown();
            }
        } catch (Exception e) {
            // 何もしない
        }
        tts = null;
        ready = false;
        super.handleOnDestroy();
    }
}
