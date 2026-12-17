package com.gitwallaby.logicchart;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Build;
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
