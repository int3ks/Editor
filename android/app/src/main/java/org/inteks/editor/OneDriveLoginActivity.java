package org.inteks.editor;

import android.app.Activity;
import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

/** Microsoft-Anmeldeseite in einer WebView; die Umleitung auf OneDrive.REDIRECT_URI wird abgefangen. */
public class OneDriveLoginActivity extends Activity {

    private String verifier;
    private boolean redeeming;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        verifier = OneDrive.newCodeVerifier();
        WebView web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handle(request.getUrl());
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                if (handle(Uri.parse(url))) view.stopLoading();
            }
        });
        setContentView(web);
        web.loadUrl(OneDrive.authorizeUrl(verifier));
    }

    private boolean handle(Uri uri) {
        if (!uri.toString().startsWith(OneDrive.REDIRECT_URI)) return false;
        if (redeeming) return true;
        final String code = uri.getQueryParameter("code");
        if (code == null) {
            String err = uri.getQueryParameter("error_description");
            Toast.makeText(this, getString(R.string.od_login_cancelled) + (err != null ? ": " + err : ""),
                    Toast.LENGTH_LONG).show();
            setResult(RESULT_CANCELED);
            finish();
            return true;
        }
        redeeming = true;
        new Thread(new Runnable() {
            public void run() {
                String error = null;
                try {
                    OneDrive.redeemCode(OneDriveLoginActivity.this, code, verifier);
                } catch (Exception e) {
                    error = e.getMessage();
                }
                final String err = error;
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (err != null) {
                            Toast.makeText(OneDriveLoginActivity.this, getString(R.string.od_login_failed, err),
                                    Toast.LENGTH_LONG).show();
                            setResult(RESULT_CANCELED);
                        } else {
                            setResult(RESULT_OK);
                        }
                        finish();
                    }
                });
            }
        }).start();
        return true;
    }
}
