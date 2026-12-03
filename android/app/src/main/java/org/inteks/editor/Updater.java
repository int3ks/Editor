package org.inteks.editor;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Updates aus den GitHub-Releases von int3ks/editor (Tags "android-v1.N", öffentliches Repo, kein Login nötig).
 * Installation über eine PackageInstaller-Session (Android fragt einmal "Unbekannte Apps installieren" und dann
 * zur Bestätigung). Beim Start höchstens alle 12 h geprüft.
 */
public class Updater {

    private static final String API = "https://api.github.com/repos/int3ks/editor/releases?per_page=30";
    private static final String TAG_PREFIX = "android-v1.";

    public static void checkOnStart(Activity a) {
        SharedPreferences p = a.getSharedPreferences("editor", Context.MODE_PRIVATE);
        long last = p.getLong("updateCheck", 0);
        if (System.currentTimeMillis() - last < 12 * 3600_000L) return;
        p.edit().putLong("updateCheck", System.currentTimeMillis()).apply();
        checkNow(a, false);
    }

    public static void checkNow(final Activity a, final boolean interactive) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    int mine = (int) (a.getPackageManager().getPackageInfo(a.getPackageName(), 0).getLongVersionCode() - 100);
                    HttpURLConnection con = (HttpURLConnection) new URL(API).openConnection();
                    con.setRequestProperty("Accept", "application/vnd.github+json");
                    JSONArray rel = new JSONArray(new String(OneDrive.readAll(con.getInputStream()), "UTF-8"));
                    int best = mine;
                    String url = null;
                    for (int i = 0; i < rel.length(); i++) {
                        JSONObject r = rel.getJSONObject(i);
                        String tag = r.optString("tag_name");
                        if (!tag.startsWith(TAG_PREFIX) || r.optBoolean("draft")) continue;
                        int n;
                        try {
                            n = Integer.parseInt(tag.substring(TAG_PREFIX.length()));
                        } catch (NumberFormatException e) {
                            continue;
                        }
                        JSONArray assets = r.optJSONArray("assets");
                        for (int k = 0; n > best && assets != null && k < assets.length(); k++) {
                            JSONObject as = assets.getJSONObject(k);
                            if (as.optString("name").endsWith(".apk")) {
                                best = n;
                                url = as.optString("browser_download_url");
                            }
                        }
                    }
                    final String apk = url;
                    final int ver = best;
                    a.runOnUiThread(new Runnable() {
                        public void run() {
                            if (apk == null) {
                                if (interactive) Toast.makeText(a, R.string.ed_update_none, Toast.LENGTH_SHORT).show();
                                return;
                            }
                            new AlertDialog.Builder(a)
                                    .setTitle(R.string.ed_update_title)
                                    .setMessage(a.getString(R.string.ed_update_available, "1." + ver))
                                    .setPositiveButton(R.string.ed_update_install, new DialogInterface.OnClickListener() {
                                        public void onClick(DialogInterface d, int w) {
                                            install(a, apk);
                                        }
                                    })
                                    .setNegativeButton(android.R.string.cancel, null)
                                    .show();
                        }
                    });
                } catch (final Exception e) {
                    if (interactive) {
                        a.runOnUiThread(new Runnable() {
                            public void run() {
                                Toast.makeText(a, a.getString(R.string.ed_update_failed, String.valueOf(e.getMessage())),
                                        Toast.LENGTH_LONG).show();
                            }
                        });
                    }
                }
            }
        }).start();
    }

    /**
     * Update herunterladen und wie ein Dateimanager als APK öffnen: so greift der eingestellte Standard-Installer
     * (z. B. SamTweak über Shizuku); ohne eigenen Standard kommt der System-Installer.
     */
    private static void install(final Activity a, final String url) {
        Toast.makeText(a, R.string.ed_update_loading, Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            public void run() {
                try {
                    File f = ApkProvider.file(a), tmp = new File(f.getPath() + ".part");
                    HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
                    con.setInstanceFollowRedirects(true);
                    try (InputStream in = con.getInputStream(); OutputStream out = new FileOutputStream(tmp)) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                    if (!tmp.renameTo(f)) throw new java.io.IOException("rename");
                    a.runOnUiThread(new Runnable() {
                        public void run() {
                            Intent i = new Intent(Intent.ACTION_VIEW)
                                    .setDataAndType(ApkProvider.URI, "application/vnd.android.package-archive")
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                            a.startActivity(i);
                        }
                    });
                } catch (final Exception e) {
                    a.runOnUiThread(new Runnable() {
                        public void run() {
                            Toast.makeText(a, a.getString(R.string.ed_update_failed, String.valueOf(e.getMessage())),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }).start();
    }
}
