package org.inteks.editor;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/**
 * OneDrive über Microsoft Graph, ohne Zusatzbibliothek (Authorization Code + PKCE, Anmeldung in
 * OneDriveLoginActivity). Nutzt die App-Registrierung von HeadSpark mit: deren Umleitungs-URI ist die allgemeine
 * "nativeclient"-Adresse, also nicht an Paketname/Signatur gebunden - im Azure-Portal muss nichts ergänzt werden.
 * Tokens in SharedPreferences "onedrive". Netzwerk-Methoden nicht im UI-Thread aufrufen.
 * Notizordner: "Editor" im OneDrive-Stamm (wie %OneDrive%\Editor am PC), siehe notesFolder/upload/delete.
 */
public class OneDrive {

    static final String CLIENT_ID = "c9c08834-475b-49ff-95b9-1a2ab3a0aca1"; // App-Registrierung "HeadSpark Musik"
    private static final String AUTHORITY = "https://login.microsoftonline.com/common/oauth2/v2.0/";
    static final String REDIRECT_URI = "https://login.microsoftonline.com/common/oauth2/nativeclient";
    private static final String SCOPES = "offline_access Files.ReadWrite"; // Schreiben für den späteren Notiz-Sync
    private static final String GRAPH = "https://graph.microsoft.com/v1.0";

    private static final Object lock = new Object();

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences("onedrive", Context.MODE_PRIVATE);
    }

    public static boolean isLoggedIn(Context c) {
        return prefs(c).getString("refresh", null) != null;
    }

    public static void logout(Context c) {
        prefs(c).edit().clear().apply();
    }

    // ---------------------------------------------------------------- Anmeldung

    static String newCodeVerifier() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        return b64(b);
    }

    static String authorizeUrl(String verifier) {
        return Uri.parse(AUTHORITY + "authorize").buildUpon()
                .appendQueryParameter("client_id", CLIENT_ID)
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("redirect_uri", REDIRECT_URI)
                .appendQueryParameter("scope", SCOPES)
                .appendQueryParameter("prompt", "select_account")
                .appendQueryParameter("code_challenge", challenge(verifier))
                .appendQueryParameter("code_challenge_method", "S256")
                .build().toString();
    }

    static void redeemCode(Context c, String code, String verifier) throws IOException {
        synchronized (lock) {
            requestToken(c, "grant_type=authorization_code&code=" + enc(code)
                    + "&redirect_uri=" + enc(REDIRECT_URI) + "&code_verifier=" + enc(verifier));
        }
    }

    private static String accessToken(Context c, boolean force) throws IOException {
        synchronized (lock) {
            SharedPreferences p = prefs(c);
            String t = p.getString("access", null);
            if (!force && t != null && p.getLong("expires", 0) > System.currentTimeMillis() + 60_000) return t;
            String refresh = p.getString("refresh", null);
            if (refresh == null) throw new IOException("not_logged_in");
            requestToken(c, "grant_type=refresh_token&refresh_token=" + enc(refresh));
            return prefs(c).getString("access", null);
        }
    }

    private static void requestToken(Context c, String body) throws IOException {
        HttpURLConnection con = (HttpURLConnection) new URL(AUTHORITY + "token").openConnection();
        con.setRequestMethod("POST");
        con.setDoOutput(true);
        con.setConnectTimeout(20_000);
        con.setReadTimeout(30_000);
        con.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        try (OutputStream os = con.getOutputStream()) {
            os.write(("client_id=" + enc(CLIENT_ID) + "&scope=" + enc(SCOPES) + "&" + body).getBytes(StandardCharsets.UTF_8));
        }
        int code = con.getResponseCode();
        String resp = new String(readAll(code < 400 ? con.getInputStream() : con.getErrorStream()), StandardCharsets.UTF_8);
        try {
            JSONObject j = new JSONObject(resp);
            if (code >= 400) {
                if ("invalid_grant".equals(j.optString("error"))) logout(c); // Refresh-Token abgelaufen -> neu anmelden
                throw new IOException(j.optString("error_description", resp));
            }
            SharedPreferences.Editor e = prefs(c).edit()
                    .putString("access", j.getString("access_token"))
                    .putLong("expires", System.currentTimeMillis() + j.optLong("expires_in", 3600) * 1000);
            String r = j.optString("refresh_token", null);
            if (r != null) e.putString("refresh", r);
            e.apply();
        } catch (JSONException ex) {
            throw new IOException("token: " + resp, ex);
        }
    }

    // ---------------------------------------------------------------- Graph

    /** Dateien/Ordner im eigenen OneDrive suchen (Name/Inhalt, wie die OneDrive-Suche), max. ~1000 Treffer. */
    public static List<JSONObject> search(Context c, String q) throws IOException {
        String url = GRAPH + "/me/drive/root/search(q='" + enc(q.replace("'", "''")).replace("+", "%20") + "')"
                + "?$select=id,name,file,folder,parentReference,lastModifiedDateTime";
        return pages(c, url, 5);
    }

    public static List<JSONObject> children(Context c, String itemId) throws IOException {
        return pages(c, GRAPH + "/me/drive/items/" + itemId + "/children?$top=999"
                + "&$select=id,name,file,folder,size,lastModifiedDateTime,eTag", 20);
    }

    public static JSONObject item(Context c, String itemId) throws IOException {
        return json(c, GRAPH + "/me/drive/items/" + itemId + "?$select=id,name,parentReference,eTag");
    }

    public static byte[] download(Context c, String itemId) throws IOException {
        return request(c, GRAPH + "/me/drive/items/" + itemId + "/content");
    }

    private static List<JSONObject> pages(Context c, String url, int maxPages) throws IOException {
        List<JSONObject> out = new ArrayList<>();
        for (int p = 0; url != null && p < maxPages; p++) {
            JSONObject j = json(c, url);
            JSONArray a = j.optJSONArray("value");
            if (a != null) for (int i = 0; i < a.length(); i++) out.add(a.optJSONObject(i));
            url = j.optString("@odata.nextLink", null);
        }
        return out;
    }

    private static JSONObject json(Context c, String url) throws IOException {
        try {
            return new JSONObject(new String(request(c, url), StandardCharsets.UTF_8));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    /** GET mit Token; bei 401 einmal mit frisch erneuertem Token. Weiterleitungen (Download) folgt HttpURLConnection. */
    private static byte[] request(Context c, String url) throws IOException {
        for (int attempt = 0; ; attempt++) {
            HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
            con.setConnectTimeout(20_000);
            con.setReadTimeout(60_000);
            con.setRequestProperty("Authorization", "Bearer " + accessToken(c, attempt > 0));
            int code = con.getResponseCode();
            if (code == 401 && attempt == 0) {
                con.disconnect();
                continue;
            }
            if (code >= 400) {
                throw new IOException("HTTP " + code + ": "
                        + new String(readAll(con.getErrorStream()), StandardCharsets.UTF_8));
            }
            return readAll(con.getInputStream());
        }
    }

    // ---------------------------------------------------------------- Notizordner (Sync)

    public static class Resp {
        public int code;
        public byte[] body;

        public JSONObject json() throws IOException {
            try {
                return new JSONObject(new String(body, StandardCharsets.UTF_8));
            } catch (JSONException e) {
                throw new IOException(e);
            }
        }
    }

    /** Beliebige Anfrage mit Token; bei 401 einmal mit erneuertem Token. Fehlercodes werden zurückgegeben, nicht geworfen. */
    static Resp call(Context c, String method, String url, byte[] body, String contentType,
                     String ifMatch, String ifNoneMatch) throws IOException {
        for (int attempt = 0; ; attempt++) {
            HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
            con.setRequestMethod(method);
            con.setConnectTimeout(20_000);
            con.setReadTimeout(60_000);
            con.setRequestProperty("Authorization", "Bearer " + accessToken(c, attempt > 0));
            if (ifMatch != null) con.setRequestProperty("If-Match", ifMatch);
            if (ifNoneMatch != null) con.setRequestProperty("If-None-Match", ifNoneMatch);
            if (body != null) {
                con.setDoOutput(true);
                con.setRequestProperty("Content-Type", contentType);
                con.setFixedLengthStreamingMode(body.length);
                try (OutputStream os = con.getOutputStream()) {
                    os.write(body);
                }
            }
            int code = con.getResponseCode();
            if (code == 401 && attempt == 0) {
                con.disconnect();
                continue;
            }
            Resp r = new Resp();
            r.code = code;
            r.body = readAll(code < 400 ? con.getInputStream() : con.getErrorStream());
            return r;
        }
    }

    /** ID des Ordners "Editor" im OneDrive-Stamm; legt ihn bei Bedarf an. */
    public static String notesFolder(Context c) throws IOException {
        String cached = prefs(c).getString("notesFolder", null);
        if (cached != null) return cached;
        Resp r = call(c, "GET", GRAPH + "/me/drive/root:/Editor?$select=id,folder", null, null, null, null);
        if (r.code == 404) {
            String body = "{\"name\":\"Editor\",\"folder\":{},\"@microsoft.graph.conflictBehavior\":\"fail\"}";
            r = call(c, "POST", GRAPH + "/me/drive/root/children", body.getBytes(StandardCharsets.UTF_8),
                    "application/json", null, null);
            if (r.code == 409) r = call(c, "GET", GRAPH + "/me/drive/root:/Editor?$select=id", null, null, null, null);
        }
        if (r.code >= 400) throw new IOException("HTTP " + r.code + ": " + new String(r.body, StandardCharsets.UTF_8));
        String id = r.json().optString("id", null);
        if (id == null) throw new IOException("notes folder: no id");
        prefs(c).edit().putString("notesFolder", id).apply();
        return id;
    }

    static void forgetNotesFolder(Context c) {
        prefs(c).edit().remove("notesFolder").apply();
    }

    /**
     * Datei im Ordner hochladen. Vorhandene Datei nur, wenn ihr eTag noch stimmt (sonst 412 = woanders geändert),
     * neue Datei nur, wenn der Name frei ist (sonst 409). Antwort: Item-JSON (id, eTag) bei 200/201.
     */
    public static Resp upload(Context c, String folderId, String name, byte[] data, String eTag) throws IOException {
        String url = GRAPH + "/me/drive/items/" + folderId + ":/" + Uri.encode(name) + ":/content"
                + (eTag == null ? "?@microsoft.graph.conflictBehavior=fail" : "");
        return call(c, "PUT", url, data, "text/plain", eTag, eTag == null ? "*" : null);
    }

    /** Löschen (landet im OneDrive-Papierkorb); mit eTag nur, wenn die Datei seitdem nicht geändert wurde. */
    public static Resp delete(Context c, String itemId, String eTag) throws IOException {
        return call(c, "DELETE", GRAPH + "/me/drive/items/" + itemId, null, null, eTag, null);
    }

    // ---------------------------------------------------------------- Hilfen

    private static String challenge(String verifier) {
        try {
            return b64(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static String b64(byte[] b) {
        return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    static byte[] readAll(InputStream is) throws IOException {
        if (is == null) return new byte[0];
        try (InputStream in = is) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }
}
