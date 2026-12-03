package org.local.portalframe;

import android.net.Uri;

/** The album sources the app knows, and which one handles a given link. */
final class AlbumSources {
    private static final AlbumSource[] ALL = { new GooglePhotosSource(), new ICloudSource() };

    private AlbumSources() {}

    /** The source for this album link, or null if no source accepts it. */
    static AlbumSource forLink(String link) {
        if (link == null) return null;
        try {
            Uri u = Uri.parse(link.trim());
            if (!"https".equals(u.getScheme())) return null;
            for (AlbumSource s : ALL) if (s.accepts(u)) return s;
        } catch (Exception ignored) {
            // fall through: not a link we understand
        }
        return null;
    }
}
