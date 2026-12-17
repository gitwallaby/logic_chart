package com.gitwallaby.logicchart;

import android.app.PendingIntent;
import android.content.Intent;
import android.content.IntentSender;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.common.api.Scope;
import com.google.android.gms.tasks.OnFailureListener;
import com.google.android.gms.tasks.OnSuccessListener;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONException;

/**
 * アプリの中で Google ドライブを使うためのログイン(g202612172319 アプリ化 g②)。
 * ページの埋め込み画面では Google のログイン小窓が使えないので、端末の Google アカウントの許可画面(Authorization API)を使う。
 * authorize({scopes:[...]}) → { accessToken }。Google Cloud に「OAuth クライアント(Android)」=パッケージ名+署名の指紋 SHA-1 の登録が要る。
 * 秘密の値はこのコードにもページにも入れない。
 */
@CapacitorPlugin(name = "LcAuth", requestCodes = { 9301 })
public class LcAuthPlugin extends Plugin {
    private static final int REQ = 9301;
    private PluginCall pending;

    @PluginMethod
    public void authorize(PluginCall call) {
        JSArray arr = call.getArray("scopes");
        List<Scope> scopes = new ArrayList<Scope>();
        try {
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) scopes.add(new Scope(arr.getString(i)));
            }
        } catch (JSONException e) {
            call.reject("scopes を読めません");
            return;
        }
        if (scopes.isEmpty()) {
            call.reject("scopes が空です");
            return;
        }
        pending = call;
        AuthorizationRequest req = AuthorizationRequest.builder().setRequestedScopes(scopes).build();
        Identity.getAuthorizationClient(getActivity())
                .authorize(req)
                .addOnSuccessListener(new OnSuccessListener<AuthorizationResult>() {
                    @Override
                    public void onSuccess(AuthorizationResult res) {
                        if (res.hasResolution()) {
                            PendingIntent pi = res.getPendingIntent();
                            try {
                                getActivity().startIntentSenderForResult(pi.getIntentSender(), REQ, null, 0, 0, 0);
                            } catch (IntentSender.SendIntentException e) {
                                fail("許可の画面を開けませんでした: " + e.getMessage());
                            }
                        } else {
                            done(res);
                        }
                    }
                })
                .addOnFailureListener(new OnFailureListener() {
                    @Override
                    public void onFailure(Exception e) {
                        fail("Google の許可を始められませんでした: " + e.getMessage());
                    }
                });
    }

    @Override
    protected void handleOnActivityResult(int requestCode, int resultCode, Intent data) {
        super.handleOnActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ) return;
        try {
            AuthorizationResult res = Identity.getAuthorizationClient(getActivity()).getAuthorizationResultFromIntent(data);
            done(res);
        } catch (ApiException e) {
            fail("Google の許可が完了しませんでした(閉じた・拒否した・登録の不一致のどれか): " + e.getStatusCode());
        } catch (Exception e) {
            fail("Google の許可の結果を読めませんでした: " + e.getMessage());
        }
    }

    private void done(AuthorizationResult res) {
        PluginCall c = pending;
        pending = null;
        if (c == null) return;
        String tok = res.getAccessToken();
        if (tok == null || tok.length() == 0) {
            c.reject("アクセスの許可は出ましたが、鍵(トークン)が空でした");
            return;
        }
        JSObject o = new JSObject();
        o.put("accessToken", tok);
        c.resolve(o);
    }

    private void fail(String msg) {
        PluginCall c = pending;
        pending = null;
        if (c != null) c.reject(msg);
    }
}
