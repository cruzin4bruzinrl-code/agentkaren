package se.rob.agentkaren;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/** Agentkåren: webbappen i en WebView + en brygga ("Phone") som låter agenterna styra telefonen. */
public class MainActivity extends Activity {
    static final String URL = "https://cruzin4bruzinrl-code.github.io/agentkaren/";
    static MainActivity inst;
    WebView web;
    PhoneBridge bridge;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        inst = this;
        web = new WebView(this);
        web.setBackgroundColor(Color.rgb(7, 8, 13));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setUserAgentString(s.getUserAgentString() + " AgentkarenApp/1");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                String h = u.getHost();
                if (h != null && h.endsWith("github.io")) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) {}
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(PermissionRequest req) { req.grant(req.getResources()); }
        });
        bridge = new PhoneBridge(this, web);
        web.addJavascriptInterface(bridge, "Phone");
        setContentView(web);
        if (b != null) web.restoreState(b); else web.loadUrl(URL);
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
    }

    @Override
    protected void onSaveInstanceState(Bundle o) { super.onSaveInstanceState(o); web.saveState(o); }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.__back?String(window.__back()):'false'", v -> {
            if (!"\"true\"".equals(v) && !"true".equals(v)) moveTaskToBack(true);
        });
    }

    @Override
    protected void onResume() { super.onResume(); web.onResume(); web.resumeTimers(); }

    @Override
    protected void onPause() {
        super.onPause();
        // Låt JavaScript fortsätta köra medan agenterna styr andra appar.
        web.resumeTimers();
    }

    @Override
    protected void onDestroy() { if (bridge != null) bridge.shutdown(); inst = null; super.onDestroy(); }

    void runJs(String js) { runOnUiThread(() -> { if (web != null) web.evaluateJavascript(js, null); }); }
}
