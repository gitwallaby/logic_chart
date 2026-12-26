package com.gitwallaby.logicchart;

import android.content.Intent;
import android.net.Uri;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/**
 * 他のアプリからの呼び出し logicchart://open?card=… / fc=… を受ける橋(g202612270022 ⑤)。
 * take() → {url}(受け取っていなければ空)。動いている間に受けたときはイベント open。
 * 起動したときの呼び出しも handleOnNewIntent に届く(BridgeActivity が起動時に呼ぶ)。
 */
@CapacitorPlugin(name = "LcLink")
public class LcLinkPlugin extends Plugin {
    private String pending = null;

    @Override
    protected void handleOnNewIntent(Intent intent) {
        super.handleOnNewIntent(intent);
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return;
        // 「最近のアプリ」から開き直したときは、前の呼び出しをもう一度開かない
        if ((intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;
        Uri u = intent.getData();
        if (u == null || !"logicchart".equals(u.getScheme())) return;
        pending = u.toString();
        intent.setData(null);
        notifyListeners("open", new JSObject(), true);
    }

    @PluginMethod
    public void take(PluginCall call) {
        JSObject o = new JSObject();
        o.put("url", pending == null ? "" : pending);
        pending = null;
        call.resolve(o);
    }
}
