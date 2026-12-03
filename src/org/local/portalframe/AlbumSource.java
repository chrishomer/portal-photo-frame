package org.local.portalframe;

import android.net.Uri;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A service a shared album can be synced from (Google Photos, iCloud, ...).
 *
 * AlbumSync owns scheduling, the download-new / delete-removed loop and status; a source only
 * knows how to read one kind of album link. Implementations are stateless and listed in
 * {@link AlbumSources}.
 */
interface AlbumSource {

    /** Shown to people, e.g. "Google Photos". */
    String name();

    /** Whether this source handles the link. Only https links reach this. */
    boolean accepts(Uri link);

    /** The album's current photos (videos left out). */
    Listing list(String link) throws IOException;

    /**
     * Download URLs, keyed by {@link Item#id}, for the photos not yet on the Portal.
     * Called right before downloading, because some services hand out URLs that expire.
     */
    Map<String, String> downloadUrls(String link, List<Item> missing) throws IOException;

    /** One photo in an album. */
    final class Item {
        /** Stable across syncs; becomes the local file name. */
        String id;
        /** When the photo was taken or added (ms since 1970), or 0 if unknown. */
        long taken;
        /** Whatever the source needs later to build the download URL. */
        String ref;
    }

    final class Listing {
        String title = "";
        final List<Item> items = new ArrayList<>();
        /** True if the album has more photos than the source could list. */
        boolean truncated;
    }
}
