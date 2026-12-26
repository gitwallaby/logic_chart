package com.gitwallaby.logicchart;

import android.os.Bundle;
import android.webkit.WebView;
import androidx.activity.EdgeToEdge;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(LcPlaybackPlugin.class);
        registerPlugin(LcAuthPlugin.class);
        registerPlugin(LcTtsPlugin.class);
        registerPlugin(LcLinkPlugin.class);
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
    }

    /** 読み上げ中(前景サービスが動いている間)は、画面を消してもページの動きを止めない */
    private void keepPageRunning() {
        if (!PlaybackService.running) return;
        try {
            final WebView w = getBridge().getWebView();
            if (w == null) return;
            w.post(new Runnable() {
                @Override
                public void run() {
                    w.onResume();
                    w.resumeTimers();
                }
            });
        } catch (Exception e) {
            // 何もしない
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        keepPageRunning();
    }

    @Override
    public void onStop() {
        super.onStop();
        keepPageRunning();
    }

    @Override
    public void onDestroy() {
        if (isFinishing()) PlaybackService.end(this);
        super.onDestroy();
    }
}
