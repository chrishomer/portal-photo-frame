package org.local.portalframe;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps a local copy of a Google Photos shared album ("anyone with the link").
 *
 * Google no longer lets apps read shared albums through its API, so this reads the album's
 * public share page, the same page a browser shows, which embeds the photo list as JSON.
 * Photos are downloaded at screen size into files/Album; photos removed from the album are
 * removed here too. Uploaded photos (files/Photos) are never touched.
 */
final class AlbumSync {
    /** Long side requested from Google; the screen is 1280, the rest is headroom for the slow zoom. */
    private static final int SIZE = 1600;
    private static final long RETRY_AFTER_FAILURE_MS = 5 * 60_000L;
    private static final String UA =
            "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";
    /** Key Google uses for video details; videos are skipped (the frame shows stills only). */
    private static final String VIDEO_KEY = "76647426";

    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean busy = new AtomicBoolean();

    private AlbumSync() {}

    static File dir(Context c) {
        File d = new File(c.getExternalFilesDir(null), "Album");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    static boolean isBusy() { return busy.get(); }

    /** Only Google Photos share links are accepted. */
    static boolean validLink(String url) {
        try {
            Uri u = Uri.parse(url.trim());
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.US);
            return "https".equals(u.getScheme())
                    && (host.equals("photos.app.goo.gl") || host.equals("photos.google.com") || host.equals("goo.gl"));
        } catch (Exception e) {
            return false;
        }
    }

    /** Sync if the interval has passed (or 5 min after a failed attempt). */
    static void syncIfDue(Context c, String why) {
        Prefs p = new Prefs(c);
        if (p.albumUrl().isEmpty()) return;
        long wait = p.albumFailed() ? RETRY_AFTER_FAILURE_MS : p.syncMinutes() * 60_000L;
        if (System.currentTimeMillis() - p.albumLastAttempt() >= wait) syncNow(c, why);
    }

    /** Sync if the last check is older than {@code ageMs}, e.g. when the slideshow opens. */
    static void syncIfOlderThan(Context c, long ageMs, String why) {
        Prefs p = new Prefs(c);
        if (!p.albumUrl().isEmpty() && System.currentTimeMillis() - p.albumLastAttempt() >= ageMs) syncNow(c, why);
    }

    /** Start a sync in the background unless one is already running. */
    static boolean syncNow(Context c, final String why) {
        final Context app = c.getApplicationContext();
        if (new Prefs(app).albumUrl().isEmpty()) return false;
        if (!busy.compareAndSet(false, true)) return false;
        worker.execute(() -> {
            try { sync(app, why); } finally { busy.set(false); }
        });
        return true;
    }

    /** Link removed: forget the album and delete its local copies. */
    static void forget(Context c) {
        new Prefs(c).edit().remove("album_url").remove("album_status").remove("album_title")
                .remove("album_ok").remove("album_attempt").remove("album_failed").apply();
        worker.execute(() -> {
            File[] fs = dir(c).listFiles();
            if (fs != null) for (File f : fs) //noinspection ResultOfMethodCallIgnored
                f.delete();
            Log.i(Prefs.TAG, "album removed, local copies deleted");
        });
    }

    // ---------- the sync itself ----------

    private static final class Item { String id, url; long taken; }

    private static void sync(Context c, String why) {
        Prefs p = new Prefs(c);
        String link = p.albumUrl();
        p.edit().putLong("album_attempt", System.currentTimeMillis()).apply();
        Log.i(Prefs.TAG, "album sync (" + why + ")");
        try {
            String[] title = {""};
            boolean[] more = {false};
            List<Item> items = parse(fetchText(link), title, more);

            File dir = dir(c);
            Set<String> keep = new HashSet<>();
            int added = 0, failed = 0;
            for (Item it : items) {
                String name = it.id.replaceAll("[^A-Za-z0-9_-]", "_") + ".jpg";
                keep.add(name);
                File f = new File(dir, name);
                if (f.exists()) continue;
                // A newer link may have been saved meanwhile; stop working on the old album.
                if (!link.equals(p.albumUrl())) return;
                try {
                    download(it.url + "=w" + SIZE + "-h" + SIZE, f);
                    if (it.taken > 0) //noinspection ResultOfMethodCallIgnored
                        f.setLastModified(it.taken);
                    added++;
                } catch (IOException e) {
                    failed++;
                    Log.w(Prefs.TAG, "album: could not download a photo: " + e.getMessage());
                }
            }
            int removed = 0;
            File[] local = dir.listFiles();
            if (local != null) {
                for (File f : local) {
                    if (!keep.contains(f.getName()) && f.delete()) removed++;
                }
            }

            String status = items.size() + " photos"
                    + (added > 0 ? ", " + added + " new" : "")
                    + (removed > 0 ? ", " + removed + " removed" : "")
                    + (failed > 0 ? ", " + failed + " could not be downloaded (will retry)" : "")
                    + (more[0] ? " (album is large; only the first page is synced)" : "");
            p.edit().putLong("album_ok", System.currentTimeMillis())
                    .putBoolean("album_failed", failed > 0)
                    .putString("album_title", title[0])
                    .putString("album_status", status)
                    .apply();
            Log.i(Prefs.TAG, "album sync done: " + status);
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.toString() : e.getMessage();
            p.edit().putBoolean("album_failed", true).putString("album_status", "Sync failed: " + msg).apply();
            Log.w(Prefs.TAG, "album sync failed: " + msg);
        }
    }

    /** Pull the photo list out of the share page's embedded data blocks. */
    private static List<Item> parse(String html, String[] titleOut, boolean[] moreOut) throws Exception {
        final String marker = "AF_initDataCallback(";
        for (int i = html.indexOf(marker); i >= 0; i = html.indexOf(marker, i + 1)) {
            int start = html.indexOf("data:", i);
            int end = start < 0 ? -1 : html.indexOf(", sideChannel", start);
            if (start < 0 || end < 0) continue;
            JSONArray d;
            try { d = new JSONArray(html.substring(start + 5, end)); } catch (Exception e) { continue; }
            // The album block: [?, [items...], nextPageToken, [albumId, title, ...], ...]
            JSONArray meta = d.optJSONArray(3);
            if (meta == null || !meta.optString(0).startsWith("AF1Qip")) continue;

            titleOut[0] = meta.optString(1, "");
            moreOut[0] = !d.optString(2, "").isEmpty();
            List<Item> out = new ArrayList<>();
            JSONArray items = d.optJSONArray(1);
            if (items == null) return out;                       // empty album
            for (int k = 0; k < items.length(); k++) {
                JSONArray it = items.optJSONArray(k);
                if (it == null) continue;
                JSONArray img = it.optJSONArray(1);
                String url = img == null ? null : img.optString(0, null);
                if (url == null || !url.startsWith("https://lh3.googleusercontent.com/")) continue;
                if (isVideo(it)) continue;
                Item item = new Item();
                item.id = it.optString(0);
                item.url = url;
                item.taken = it.optLong(2, 0);
                if (!item.id.isEmpty()) out.add(item);
            }
            return out;
        }
        throw new IOException("album not found: the link may be wrong, or the album is no longer shared");
    }

    private static boolean isVideo(JSONArray it) {
        for (int i = it.length() - 1; i >= 0; i--) {
            Object o = it.opt(i);
            if (o instanceof JSONObject && ((JSONObject) o).has(VIDEO_KEY)) return true;
        }
        return false;
    }

    // ---------- HTTP ----------

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(20_000);
        h.setReadTimeout(30_000);
        h.setInstanceFollowRedirects(true);
        h.setRequestProperty("User-Agent", UA);
        h.setRequestProperty("Accept-Language", "en");
        int code = h.getResponseCode();
        if (code != 200) { h.disconnect(); throw new IOException("HTTP " + code); }
        return h;
    }

    private static String fetchText(String url) throws IOException {
        HttpURLConnection h = open(url);
        try (InputStream in = h.getInputStream()) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                b.write(buf, 0, n);
                if (b.size() > 20 * 1024 * 1024) throw new IOException("album page too large");
            }
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            h.disconnect();
        }
    }

    private static void download(String url, File dest) throws IOException {
        HttpURLConnection h = open(url);
        File tmp = new File(dest.getParentFile(), "." + dest.getName() + ".part");
        try (InputStream in = h.getInputStream(); FileOutputStream out = new FileOutputStream(tmp)) {
            String type = h.getContentType();
            if (type != null && !type.startsWith("image/")) throw new IOException("not an image: " + type);
            byte[] buf = new byte[64 * 1024];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                total += n;
                if (total > 30L * 1024 * 1024) throw new IOException("photo too large");
            }
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        } finally {
            h.disconnect();
        }
        if (!tmp.renameTo(dest)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("could not save");
        }
    }
}
