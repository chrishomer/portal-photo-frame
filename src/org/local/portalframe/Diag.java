package org.local.portalframe;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Keeps the last crash on disk so the next check-in can report it. */
final class Diag {
    static final String CRASH_FILE = "last-crash.txt";
    private static boolean installed;

    private Diag() {}

    static synchronized void install(Context c) {
        if (installed) return;
        installed = true;
        final File f = new File(c.getApplicationContext().getFilesDir(), CRASH_FILE);
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try (FileOutputStream out = new FileOutputStream(f)) {
                StringWriter sw = new StringWriter();
                e.printStackTrace(new PrintWriter(sw));
                String text = new java.util.Date() + " in thread " + t.getName() + "\n" + sw;
                out.write(text.substring(0, Math.min(text.length(), 16_000)).getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) {
                // nothing more we can do while crashing
            }
            if (previous != null) previous.uncaughtException(t, e);
        });
        Log.i(Prefs.TAG, "crash reporting ready");
    }

    /** The last crash, or null if there was none since the last successful check-in. */
    static String lastCrash(Context c) {
        File f = new File(c.getFilesDir(), CRASH_FILE);
        if (!f.isFile()) return null;
        try {
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }
}
