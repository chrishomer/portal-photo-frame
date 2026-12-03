package org.local.portalframe;

import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Google Photos shared albums ("anyone with the link").
 *
 * Google no longer lets apps read shared albums through its API, so this reads the album's
 * public share page, the same page a browser shows, which embeds the photo list as JSON.
 */
final class GooglePhotosSource implements AlbumSource {
    /** Key Google uses for video details; videos are skipped (the frame shows stills only). */
    private static final String VIDEO_KEY = "76647426";

    @Override public String name() { return "Google Photos"; }

    @Override public boolean accepts(Uri link) {
        String host = link.getHost() == null ? "" : link.getHost().toLowerCase(Locale.US);
        return host.equals("photos.app.goo.gl") || host.equals("photos.google.com") || host.equals("goo.gl");
    }

    @Override public Listing list(String link) throws IOException {
        try {
            return parse(Http.fetchText(link));
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("could not read the album page: " + e.getMessage(), e);
        }
    }

    @Override public Map<String, String> downloadUrls(String link, List<Item> missing) {
        Map<String, String> urls = new HashMap<>();
        int s = AlbumSync.LONG_SIDE;
        for (Item it : missing) urls.put(it.id, it.ref + "=w" + s + "-h" + s);
        return urls;
    }

    /** Pull the photo list out of the share page's embedded data blocks. */
    private static Listing parse(String html) throws Exception {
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

            Listing out = new Listing();
            out.title = meta.optString(1, "");
            out.truncated = !d.optString(2, "").isEmpty();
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
                item.ref = url;
                item.taken = it.optLong(2, 0);
                if (!item.id.isEmpty()) out.items.add(item);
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
}
