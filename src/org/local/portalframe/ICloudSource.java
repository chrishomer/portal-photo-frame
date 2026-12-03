package org.local.portalframe;

import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * iCloud shared albums with "Public Website" turned on
 * (links like https://www.icloud.com/sharedalbum/#B0aG...).
 *
 * Reads the same two endpoints the album's public web page uses:
 * {@code webstream} lists the photos and their sizes, {@code webasseturls} turns them into
 * download URLs. Both are POSTs to a per-album server; any server answers 330 with the right one
 * in X-Apple-MMe-Host. Download URLs expire after about 20 minutes, so AlbumSync asks for them
 * in small batches just before downloading.
 */
final class ICloudSource implements AlbumSource {
    private static final String FIRST_HOST = "p23-sharedstreams.icloud.com";

    @Override public String name() { return "iCloud"; }

    @Override public boolean accepts(Uri link) {
        String host = link.getHost() == null ? "" : link.getHost().toLowerCase(Locale.US);
        String path = link.getPath() == null ? "" : link.getPath();
        return (host.equals("www.icloud.com") || host.equals("icloud.com"))
                && path.startsWith("/sharedalbum") && !token(link.toString()).isEmpty();
    }

    @Override public Listing list(String link) throws IOException {
        JSONObject d = post(token(link), "webstream", "{\"streamCtag\":null}");
        Listing out = new Listing();
        out.title = d.optString("streamName", "");
        JSONArray photos = d.optJSONArray("photos");
        if (photos == null) throw new IOException("iCloud changed its album page; sync needs an update");
        for (int i = 0; i < photos.length(); i++) {
            JSONObject p = photos.optJSONObject(i);
            if (p == null || "video".equals(p.optString("mediaAssetType"))) continue;
            String checksum = pickDerivative(p.optJSONObject("derivatives"));
            Item it = new Item();
            it.id = p.optString("photoGuid", "");
            it.ref = checksum;
            it.taken = parseTime(p.optString("dateCreated", p.optString("batchDateCreated", "")));
            if (!it.id.isEmpty() && checksum != null) out.items.add(it);
        }
        return out;
    }

    @Override public Map<String, String> downloadUrls(String link, List<Item> missing) throws IOException {
        JSONArray guids = new JSONArray();
        for (Item it : missing) guids.put(it.id);
        JSONObject d = post(token(link), "webasseturls", "{\"photoGuids\":" + guids + "}");
        JSONObject items = d.optJSONObject("items");
        Map<String, String> urls = new HashMap<>();
        if (items == null) return urls;
        for (Item it : missing) {
            JSONObject u = items.optJSONObject(it.ref);
            if (u == null) continue;
            String loc = u.optString("url_location", ""), path = u.optString("url_path", "");
            if (!loc.isEmpty() && path.startsWith("/")) urls.put(it.id, "https://" + loc + path);
        }
        return urls;
    }

    // ---------- helpers ----------

    /** The album token: the part of the #fragment before any ';'. */
    static String token(String link) {
        int hash = link.indexOf('#');
        if (hash < 0) return "";
        String t = link.substring(hash + 1);
        int semi = t.indexOf(';');
        if (semi >= 0) t = t.substring(0, semi);
        return t.matches("[A-Za-z0-9_-]+") ? t : "";
    }

    /** POST to the album's server, following iCloud's 330 "use this host" answer once. */
    private static JSONObject post(String token, String endpoint, String body) throws IOException {
        String host = FIRST_HOST;
        for (int attempt = 0; attempt < 2; attempt++) {
            Http.Response r = Http.postJson("https://" + host + "/" + token + "/sharedstreams/" + endpoint, body);
            if (r.code == 330) {
                String next = r.header("X-Apple-MMe-Host");
                if (next == null) {
                    try { next = new JSONObject(r.body).optString("X-Apple-MMe-Host", null); } catch (Exception ignored) {}
                }
                if (next == null || !next.matches("[a-z0-9-]+\\.icloud\\.com")) throw new IOException("iCloud redirect without a host");
                host = next;
                continue;
            }
            if (r.code == 404) throw new IOException("album not found: the link may be wrong, or Public Website is off");
            if (r.code != 200) throw new IOException("HTTP " + r.code);
            try {
                return new JSONObject(r.body);
            } catch (Exception e) {
                throw new IOException("iCloud changed its album page; sync needs an update");
            }
        }
        throw new IOException("iCloud kept redirecting");
    }

    /**
     * The checksum of the size to download: the smallest whose long side is at least
     * {@link AlbumSync#LONG_SIDE}, otherwise the largest there is.
     */
    private static String pickDerivative(JSONObject derivatives) {
        if (derivatives == null) return null;
        String best = null, largest = null;
        int bestSide = Integer.MAX_VALUE, largestSide = -1;
        for (Iterator<String> keys = derivatives.keys(); keys.hasNext(); ) {
            JSONObject v = derivatives.optJSONObject(keys.next());
            if (v == null || v.optString("checksum", "").isEmpty()) continue;
            int side = Math.max(v.optInt("width", 0), v.optInt("height", 0));   // sent as strings
            if (side >= AlbumSync.LONG_SIDE && side < bestSide) { best = v.optString("checksum"); bestSide = side; }
            if (side > largestSide) { largest = v.optString("checksum"); largestSide = side; }
        }
        return best != null ? best : largest;
    }

    private static long parseTime(String iso) {
        try {
            return java.time.Instant.parse(iso).toEpochMilli();
        } catch (Exception e) {
            return 0;
        }
    }
}
