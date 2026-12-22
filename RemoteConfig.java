package com.example.safemsg;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The list of file-upload sites can be changed WITHOUT a new app version: a small hosts.json in your own GitHub repository
 * (raw.githubusercontent.com). The app reads it when a chat is opened (at most every 10 minutes), keeps the last good copy,
 * and falls back to the built-in list when it cannot be reached or is not valid.
 * Files are encrypted on the phone before upload, so a site in this list only ever sees unreadable data.
 */
final class RemoteConfig {
    private RemoteConfig() { }

    /** Put your own repository first; more mirrors can follow. Entries that still contain YOUR_GITHUB_USER are ignored. */
    static final String[] HOSTS_URLS = {
            "https://raw.githubusercontent.com/YOUR_GITHUB_USER/rasa-config/main/hosts.json"
    };

    private static final String K_JSON = "remote_hosts_json";
    private static final String K_AT = "remote_hosts_at";
    private static final long EVERY_MS = 10 * 60 * 1000L;
    private static final Pattern NAME = Pattern.compile("[a-z0-9_-]{2,24}");
    private static volatile boolean busy;

    /** Reads the file in the background if the last check is older than 10 minutes. Never throws, never blocks. */
    static void refreshAsync(final Context ctx) {
        final Context c = ctx.getApplicationContext();
        if (busy || System.currentTimeMillis() - Prefs.getLong(c, K_AT, 0L) < EVERY_MS) return;
        busy = true;
        Bg.run(() -> {
            try {
                Prefs.setLong(c, K_AT, System.currentTimeMillis());
                for (String u : HOSTS_URLS) {
                    if (u == null || u.contains("YOUR_GITHUB_USER")) continue;
                    try {
                        String text = get(u);
                        if (parse(text) != null) { Prefs.setStr(c, K_JSON, text); return; }   // only a valid file replaces the old one
                    } catch (Exception ignored) { /* next mirror */ }
                }
            } finally { busy = false; }
        });
    }

    /** The upload sites to use now: the saved remote list, or null (= use the built-in list). */
    static FileHosts.Host[] hosts(Context c) {
        try {
            String text = Prefs.getStr(c, K_JSON, "");
            if (text.isEmpty()) return null;
            List<FileHosts.Host> l = parse(text);
            return l == null || l.isEmpty() ? null : l.toArray(new FileHosts.Host[0]);
        } catch (Exception e) { return null; }
    }

    /** Where the list of proxy links is read from: "proxy_sources" in the saved hosts.json, else the built-in address. */
    static String[] proxySources(Context c) {
        try {
            String text = Prefs.getStr(c, K_JSON, "");
            if (!text.isEmpty()) {
                JSONArray a = new JSONObject(text).optJSONArray("proxy_sources");
                List<String> l = new ArrayList<>();
                for (int i = 0; a != null && i < a.length() && l.size() < 5; i++) {
                    String u = a.optString(i, "");
                    if (u.startsWith("https://")) l.add(u);
                }
                if (!l.isEmpty()) return l.toArray(new String[0]);
            }
        } catch (Exception ignored) { }
        return ProxyManager.DEFAULT_SOURCES;
    }

    private static String get(String url) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(6000);
        h.setReadTimeout(8000);
        h.setRequestProperty("Cache-Control", "no-cache");
        try {
            if (h.getResponseCode() != 200) throw new Exception("HTTP " + h.getResponseCode());
            try (InputStream in = h.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] b = new byte[8192]; int n, total = 0;
                while ((n = in.read(b)) != -1) { total += n; if (total > 64 * 1024) throw new Exception("TOO_BIG"); out.write(b, 0, n); }
                return out.toString("UTF-8");
            }
        } finally { h.disconnect(); }
    }

    /**
     * {"version":1,"hosts":[{"name":"pomf2","url":"https://...","field":"files[]","parse":"pomf","limit_mb":200,
     *   "tier":0,"raw":null,"extra":{"k":"v"},"enabled":true}, ...]}
     * parse: text | pomf | tmpfiles | auto | bin.  tier: 0 = reachable in Iran without VPN, 1 = needs VPN.
     * Returns null when the file is not valid (the old copy is then kept).
     */
    static List<FileHosts.Host> parse(String text) {
        try {
            JSONArray arr = new JSONObject(text).getJSONArray("hosts");
            List<FileHosts.Host> out = new ArrayList<>();
            for (int i = 0; i < arr.length() && out.size() < 12; i++) {
                JSONObject o = arr.getJSONObject(i);
                if (!o.optBoolean("enabled", true)) continue;
                String name = o.optString("name", "");
                String url = o.optString("url", "");
                String parse = o.optString("parse", "auto");
                String raw = o.isNull("raw") ? null : o.optString("raw", null);
                if (!NAME.matcher(name).matches() || !url.startsWith("https://")) continue;   // https only
                if (!parse.matches("text|pomf|tmpfiles|auto|bin")) continue;
                if (raw != null && !raw.equals("PUT") && !raw.equals("POST")) raw = null;
                long limit = Math.max(1, Math.min(200, o.optLong("limit_mb", 200))) << 20;
                JSONObject ex = o.optJSONObject("extra");
                String[][] extra = new String[ex == null ? 0 : ex.length()][];
                if (ex != null) {
                    int k = 0;
                    java.util.Iterator<String> it = ex.keys();
                    while (it.hasNext()) { String key = it.next(); extra[k++] = new String[]{key, ex.optString(key, "")}; }
                }
                FileHosts.Host h = new FileHosts.Host(name, url, o.optString("field", "file"), extra, limit, parse, raw);
                h.tier = o.optInt("tier", 0) == 1 ? 1 : 0;
                out.add(h);
            }
            return out.isEmpty() ? null : out;
        } catch (Exception e) { return null; }
    }
}
