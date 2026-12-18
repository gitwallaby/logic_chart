package com.gitwallaby.logicchart;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Build;
import android.view.View;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/**
 * ページ(logic_chart.html)から、通知欄・前景サービス・音声フォーカスを使うための橋(g202612172319 アプリ化 g②)。
 * set({title, text, playing, mode}) / end() / イベント action{name: play|pause|next|prev}・focus{state: gain|loss|transient|duck}
 */
@CapacitorPlugin(name = "LcPlayback")
public class LcPlaybackPlugin extends Plugin {
    static volatile LcPlaybackPlugin inst;
    private boolean askedNotif = false;

    @Override
    public void load() {
        inst = this;
    }

    @PluginMethod
    public void set(PluginCall call) {
        String t = call.getString("title", "ロジックチャート");
        String x = call.getString("text", "");
        boolean p = call.getBoolean("playing", true);
        String m = call.getString("mode", null);
        if (m != null && (m.equals("mix") || m.equals("duck") || m.equals("exclusive"))) PlaybackService.focusMode = m;
        askNotifOnce();
        try {
            PlaybackService.post(getContext(), t, x, p);
            call.resolve();
        } catch (Exception e) {
            call.reject("通知つきの再生を始められませんでした: " + e.getMessage());
        }
    }

    @PluginMethod
    public void end(PluginCall call) {
        PlaybackService.end(getContext());
        call.resolve();
    }

    /**
     * 画面の上下で、時計・通知のバーや下のボタン帯に隠れている高さ(CSS の px)を返す(g202612181550 (3)(a))。
     * すでに画面の部品がバーの下に収まっている分は引く(二重に空けないため)。
     */
    @PluginMethod
    public void insets(final PluginCall call) {
        getActivity().runOnUiThread(new Runnable() {
            @Override
            public void run() {
                JSObject o = new JSObject();
                o.put("top", 0);
                o.put("bottom", 0);
                try {
                    View dec = getActivity().getWindow().getDecorView();
                    WindowInsetsCompat wi = ViewCompat.getRootWindowInsets(dec);
                    View wv = getBridge().getWebView();
                    if (wi != null && wv != null) {
                        Insets b = wi.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                        int[] loc = new int[2];
                        wv.getLocationInWindow(loc);
                        int topCover = Math.max(0, b.top - loc[1]);
                        int botCover = Math.max(0, (loc[1] + wv.getHeight()) - (dec.getHeight() - b.bottom));
                        float d = getContext().getResources().getDisplayMetrics().density;
                        o.put("top", Math.round(topCover / d));
                        o.put("bottom", Math.round(botCover / d));
                    }
                } catch (Exception e) {
                    // 測れなければ 0 のまま(ページ側の既定の余白を使う)
                }
                call.resolve(o);
            }
        });
    }

    private void askNotifOnce() {
        if (askedNotif || Build.VERSION.SDK_INT < 33) return;
        askedNotif = true;
        try {
            if (getContext().checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                getActivity().requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, 9302);
            }
        } catch (Exception e) {
            // 許可の確認が出せなくても再生は続ける
        }
    }

    static void emit(String name) {
        LcPlaybackPlugin p = inst;
        if (p == null) return;
        JSObject o = new JSObject();
        o.put("name", name);
        p.notifyListeners("action", o);
    }

    static void emitFocus(String state) {
        LcPlaybackPlugin p = inst;
        if (p == null) return;
        JSObject o = new JSObject();
        o.put("state", state);
        p.notifyListeners("focus", o);
    }
}
