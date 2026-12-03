package org.inteks.editor;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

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

    private static void install(final Activity a, final String url) {
        if (!a.getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(a, R.string.ed_update_allow, Toast.LENGTH_LONG).show();
            a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.getPackageName())));
            return;
        }
        Toast.makeText(a, R.string.ed_update_loading, Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            public void run() {
                try {
                    PackageInstaller pi = a.getPackageManager().getPackageInstaller();
                    PackageInstaller.SessionParams params =
                            new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                    params.setAppPackageName(a.getPackageName());
                    int id = pi.createSession(params);
                    try (PackageInstaller.Session s = pi.openSession(id)) {
                        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
                        con.setInstanceFollowRedirects(true);
                        try (InputStream in = con.getInputStream(); OutputStream out = s.openWrite("editor.apk", 0, -1)) {
                            byte[] buf = new byte[65536];
                            int n;
                            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                            s.fsync(out);
                        }
                        Intent i = new Intent(a, Result.class);
                        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                                | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                        s.commit(PendingIntent.getBroadcast(a, id, i, flags).getIntentSender());
                    }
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

    /** Rückmeldung des PackageInstallers: Bestätigungsdialog anzeigen bzw. Fehler melden. */
    public static class Result extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent i) {
            int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } else if (status != PackageInstaller.STATUS_SUCCESS) {
                Toast.makeText(c, c.getString(R.string.ed_update_failed,
                        String.valueOf(i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))), Toast.LENGTH_LONG).show();
            }
        }
    }
}
