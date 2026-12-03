package org.local.portalframe;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Photos live in the app's own folders under /sdcard/Android/data/io.github.patm85.photoframe/files:
 *   Photos/  uploaded from the web page (or adb)
 *   Album/   copies of the shared album (Google Photos or iCloud), managed by AlbumSync
 * The slideshow shows both.
 *
 * The play order is remembered across restarts: the photos still to come in this round, and a
 * history of the ones shown (for swiping back), with the position in it. So the frame picks up
 * where it stopped instead of starting over.
 */
final class PhotoLibrary {
    private final File dir;
    private final File albumDir;
    private final List<File> queue = new ArrayList<>();
    private static final int HISTORY_MAX = 100;
    private final List<File> history = new ArrayList<>();
    private int pos = -1;                       // index in history of the photo on screen
    private final SharedPreferences state;

    PhotoLibrary(Context c) {
        dir = new File(c.getExternalFilesDir(null), "Photos");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        albumDir = AlbumSync.dir(c);
        state = c.getSharedPreferences("play_order", Context.MODE_PRIVATE);
        load();
    }

    private synchronized void load() {
        for (String p : state.getString("queue", "").split("\n")) {
            if (p.isEmpty()) continue;
            File f = new File(p);
            if (f.exists()) queue.add(f);
        }
        for (String p : state.getString("history", "").split("\n")) {
            if (!p.isEmpty()) history.add(new File(p));
        }
        pos = Math.min(state.getInt("pos", -1), history.size() - 1);
    }

    private void save() {
        state.edit().putString("queue", join(queue)).putString("history", join(history)).putInt("pos", pos).commit();   // on the decoder thread: write now
    }

    private static String join(List<File> files) {
        StringBuilder sb = new StringBuilder();
        for (File f : files) sb.append(f.getPath()).append('\n');
        return sb.toString();
    }

    /** The photo that was on screen last (also after a restart), or null. */
    synchronized File current() {
        if (pos >= 0 && pos < history.size() && history.get(pos).exists()) return history.get(pos);
        return null;
    }

    /** One step back in the history of shown photos, or null at the start of it. */
    synchronized File previous() {
        while (pos > 0) {
            File f = history.get(--pos);
            if (f.exists()) { save(); return f; }
            history.remove(pos);                // gone since: drop it; pos now points one further on
        }
        return null;
    }

    File dir() { return dir; }

    /** Everything the slideshow shows: uploads plus the synced album. */
    List<File> list() {
        List<File> out = uploads();
        out.addAll(album());
        return out;
    }

    List<File> uploads() { return images(dir); }
    List<File> album()   { return images(albumDir); }

    private static List<File> images(File folder) {
        File[] files = folder.listFiles((d, name) -> {
            String n = name.toLowerCase(Locale.US);
            return !n.startsWith(".") && (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")
                    || n.endsWith(".webp") || n.endsWith(".heic") || n.endsWith(".heif"));
        });
        List<File> out = files == null ? new ArrayList<>() : new ArrayList<>(Arrays.asList(files));
        Collections.sort(out);
        return out;
    }

    int count() { return list().size(); }

    static final int ANY = 0, LANDSCAPE = 1, PORTRAIT = -1;

    /**
     * Next photo. With {@code want} = LANDSCAPE or PORTRAIT only photos of that shape (or square-ish
     * ones, which suit both) are picked; if there are none at all, any photo is used instead.
     * The folders are rescanned whenever a round is finished, so new photos show up.
     */
    synchronized File next(boolean shuffle, int want) {
        // After swiping back, going forward again replays the history first.
        for (int j = pos + 1; j < history.size(); j++) {
            File f = history.get(j);
            if (!f.exists()) continue;
            int s = shape(f);
            if (want == ANY || s == ANY || s == want) { pos = j; save(); return f; }
        }
        File f = pick(shuffle, want);
        if (f != null) {
            history.add(f);
            while (history.size() > HISTORY_MAX) history.remove(0);
            pos = history.size() - 1;
        }
        save();
        return f;
    }

    private File pick(boolean shuffle, int want) {
        for (int round = 0; round < 2; round++) {
            if (queue.isEmpty() || round == 1) {
                queue.clear();
                queue.addAll(list());
                if (shuffle) Collections.shuffle(queue);
            }
            for (int i = 0; i < queue.size(); i++) {
                File f = queue.get(i);
                if (!f.exists()) { queue.remove(i--); continue; }
                int s = shape(f);
                if (want == ANY || s == ANY || s == want) { queue.remove(i); return f; }
            }
        }
        // Nothing of the wanted shape: show whatever there is rather than nothing.
        if (queue.isEmpty()) { queue.addAll(list()); if (shuffle) Collections.shuffle(queue); }
        return queue.isEmpty() ? null : queue.remove(0);
    }

    private final java.util.Map<String, Integer> shapes = new java.util.HashMap<>();

    /** LANDSCAPE, PORTRAIT, or ANY for square-ish photos; honours EXIF rotation. Cached. */
    synchronized int shape(File f) {
        String key = f.getPath() + ":" + f.lastModified();
        Integer cached = shapes.get(key);
        if (cached != null) return cached;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        int w = o.outWidth, h = o.outHeight;
        try {
            int ori = new ExifInterface(f.getPath()).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (ori == ExifInterface.ORIENTATION_ROTATE_90 || ori == ExifInterface.ORIENTATION_ROTATE_270
                    || ori == ExifInterface.ORIENTATION_TRANSPOSE || ori == ExifInterface.ORIENTATION_TRANSVERSE) {
                int t = w; w = h; h = t;
            }
        } catch (Exception ignored) {}
        int s = ANY;
        if (w > 0 && h > 0) {
            float r = (float) w / h;
            if (r > 1.1f) s = LANDSCAPE; else if (r < 0.91f) s = PORTRAIT;
        }
        shapes.put(key, s);
        return s;
    }

    /** Decode no larger than needed for the screen, honouring EXIF rotation. */
    static Bitmap decode(File f, int maxW, int maxH) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;

        int rotation = 0;
        try {
            int ori = new ExifInterface(f.getPath()).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (ori == ExifInterface.ORIENTATION_ROTATE_90) rotation = 90;
            else if (ori == ExifInterface.ORIENTATION_ROTATE_180) rotation = 180;
            else if (ori == ExifInterface.ORIENTATION_ROTATE_270) rotation = 270;
        } catch (Exception ignored) {}

        int w = rotation % 180 == 0 ? o.outWidth : o.outHeight;
        int h = rotation % 180 == 0 ? o.outHeight : o.outWidth;
        int sample = 1;
        // Keep a little headroom (x1.2) for the slow zoom.
        while (w / (sample * 2) >= maxW * 1.2 && h / (sample * 2) >= maxH * 1.2) sample *= 2;

        o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
        if (b == null || rotation == 0) return b;
        Matrix m = new Matrix();
        m.postRotate(rotation);
        Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        if (r != b) b.recycle();
        return r;
    }

    /** Cheap blur for the backdrop: shrink hard, let the ImageView scale it back up with filtering. */
    static Bitmap backdrop(Bitmap src) {
        // Shrink in halving steps (each step averages pixels), then grow back in doubling steps
        // with bilinear filtering: a smooth, cheap approximation of a gaussian blur.
        Bitmap b = src;
        int w = src.getWidth(), h = src.getHeight();
        while (w > 24 && h > 24) {
            w /= 2; h /= 2;
            Bitmap n = Bitmap.createScaledBitmap(b, w, h, true);
            if (b != src) b.recycle();
            b = n;
        }
        for (int i = 0; i < 4; i++) {
            w *= 2; h *= 2;
            Bitmap n = Bitmap.createScaledBitmap(b, w, h, true);
            b.recycle();
            b = n;
        }
        return b;
    }
}
