package org.local.portalframe;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps a local copy of a shared album. Which service the album lives on is up to the
 * {@link AlbumSource} that accepts the link (see {@link AlbumSources}).
 *
 * Photos are downloaded at screen size into files/Album; photos removed from the album are
 * removed here too. Uploaded photos (files/Photos) are never touched.
 */
final class AlbumSync {
    /**
     * Long side to download. Portal screens are 1280 or 1920 wide; the rest is headroom for the
     * slow zoom. Also the largest size iCloud keeps for shared albums (2048).
     */
    static final int LONG_SIDE = 2048;
    /** Photos per request for download URLs. */
    private static final int URL_BATCH = 25;
    private static final long RETRY_AFTER_FAILURE_MS = 5 * 60_000L;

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

    /** Whether some album source understands this link. */
    static boolean validLink(String url) { return AlbumSources.forLink(url) != null; }

    /**
     * Link a new album (or remove it with ""): drops the old album's copies and starts the first
     * sync. Returns false, changing nothing, if no source understands the link.
     */
    static boolean setLink(Context c, String url) {
        Prefs prefs = new Prefs(c);
        if (url.isEmpty()) {
            if (!prefs.albumUrl().isEmpty()) forget(c);
            Log.i(Prefs.TAG, "album link removed");
            return true;
        }
        if (!validLink(url)) return false;
        if (!url.equals(prefs.albumUrl())) {
            if (!prefs.albumUrl().isEmpty()) forget(c);
            prefs.put("album_url", url);
            prefs.edit().putString("album_status", "Waiting for first sync…").putBoolean("album_failed", false).apply();
            Log.i(Prefs.TAG, "album link set");
            syncNow(c, "new album link");
        }
        return true;
    }

    /** Name of the service the linked album is on, e.g. "Google Photos", or "" if none. */
    static String sourceName(String url) {
        AlbumSource s = AlbumSources.forLink(url);
        return s == null ? "" : s.name();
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

    private static String fileName(AlbumSource.Item it) {
        return it.id.replaceAll("[^A-Za-z0-9_-]", "_") + ".jpg";
    }

    private static void sync(Context c, String why) {
        Prefs p = new Prefs(c);
        String link = p.albumUrl();
        p.edit().putLong("album_attempt", System.currentTimeMillis()).apply();
        Log.i(Prefs.TAG, "album sync (" + why + ")");
        try {
            AlbumSource source = AlbumSources.forLink(link);
            if (source == null) throw new IOException("this kind of album link isn't supported");
            AlbumSource.Listing listing = source.list(link);

            File dir = dir(c);
            Set<String> keep = new HashSet<>();
            List<AlbumSource.Item> missing = new ArrayList<>();
            for (AlbumSource.Item it : listing.items) {
                String name = fileName(it);
                keep.add(name);
                if (!new File(dir, name).exists()) missing.add(it);
            }

            int added = 0, failed = 0;
            // Ask for download URLs a batch at a time: some sources' URLs expire within minutes.
            for (int from = 0; from < missing.size(); from += URL_BATCH) {
                List<AlbumSource.Item> batch = missing.subList(from, Math.min(from + URL_BATCH, missing.size()));
                Map<String, String> urls = source.downloadUrls(link, batch);
                for (AlbumSource.Item it : batch) {
                    // A newer link may have been saved meanwhile; stop working on the old album.
                    if (!link.equals(p.albumUrl())) return;
                    String url = urls.get(it.id);
                    if (url == null) { failed++; continue; }
                    File f = new File(dir, fileName(it));
                    try {
                        Http.download(url, f);
                        if (it.taken > 0) //noinspection ResultOfMethodCallIgnored
                            f.setLastModified(it.taken);
                        added++;
                    } catch (IOException e) {
                        failed++;
                        Log.w(Prefs.TAG, "album: could not download a photo: " + e.getMessage());
                    }
                }
            }
            int removed = 0;
            File[] local = dir.listFiles();
            if (local != null) {
                for (File f : local) {
                    if (!keep.contains(f.getName()) && f.delete()) removed++;
                }
            }

            String status = listing.items.size() + " photos"
                    + (added > 0 ? ", " + added + " new" : "")
                    + (removed > 0 ? ", " + removed + " removed" : "")
                    + (failed > 0 ? ", " + failed + " could not be downloaded (will retry)" : "")
                    + (listing.truncated ? " (album is large; only the first page is synced)" : "");
            p.edit().putLong("album_ok", System.currentTimeMillis())
                    .putBoolean("album_failed", failed > 0)
                    .putString("album_title", listing.title)
                    .putString("album_status", status)
                    .apply();
            Log.i(Prefs.TAG, "album sync done (" + source.name() + "): " + status);
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.toString() : e.getMessage();
            p.edit().putBoolean("album_failed", true).putString("album_status", "Sync failed: " + msg).apply();
            Log.w(Prefs.TAG, "album sync failed: " + msg);
        }
    }
}
