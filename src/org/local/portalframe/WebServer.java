package org.local.portalframe;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Small HTTP server on the local network so photos can be added from a phone or computer.
 *
 *   GET    /                    upload page (assets/index.html)
 *   GET    /api/photos          JSON list of photos
 *   PUT    /api/photos/<name>   upload one photo (raw bytes in the body)
 *   DELETE /api/photos/<name>   delete one photo
 *   GET    /thumb/<name>        small JPEG preview
 *   GET    /api/album           shared album link (Google Photos or iCloud), sync settings and status
 *   POST   /api/album           {"url": "...", "minutes": 30}  (empty url = stop syncing)
 *   POST   /api/album/sync      sync now
 *   GET    /thumb/album/<name>  preview of a synced album photo
 *
 * Every /api and /thumb request needs the PIN shown in the app's settings, either in an
 * X-PIN header or a ?pin= query parameter. Plain HTTP on the home network only.
 */
final class WebServer {
    static final int PORT = 8080;
    private static final long MAX_UPLOAD = 60L * 1024 * 1024;
    private static final int THUMB = 320;

    private final Context ctx;
    private final PhotoLibrary library;
    private final Prefs prefs;
    private final File thumbs;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private ServerSocket server;
    private volatile boolean running;
    private int badPins;
    private long lockedUntil;

    WebServer(Context c) {
        ctx = c.getApplicationContext();
        library = new PhotoLibrary(ctx);
        prefs = new Prefs(ctx);
        thumbs = new File(ctx.getCacheDir(), "thumbs");
        //noinspection ResultOfMethodCallIgnored
        thumbs.mkdirs();
    }

    void start() {
        if (running) return;
        running = true;
        Thread t = new Thread(() -> {
            try (ServerSocket ss = new ServerSocket(PORT)) {
                server = ss;
                Log.i(Prefs.TAG, "upload page at " + address(ctx));
                while (running) {
                    final Socket s = ss.accept();
                    pool.execute(() -> handle(s));
                }
            } catch (IOException e) {
                if (running) Log.w(Prefs.TAG, "web server stopped: " + e);
            }
        }, "web-server");
        t.setDaemon(true);
        t.start();
    }

    void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (IOException ignored) {}
        pool.shutdownNow();
    }

    /** "http://192.168.x.y:8080" for the Wi-Fi interface, or null when not on a network. */
    static String address(Context c) {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        return "http://" + a.getHostAddress() + ":" + PORT;
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    // ---------- request handling ----------

    private static final class Request {
        String method, path;
        Map<String, String> query = new HashMap<>();
        Map<String, String> headers = new HashMap<>();
        long contentLength;
        InputStream body;
    }

    private void handle(Socket s) {
        try (Socket sock = s) {
            sock.setSoTimeout(30_000);
            InputStream in = new BufferedInputStream(sock.getInputStream());
            OutputStream out = sock.getOutputStream();
            Request r = parse(in);
            if (r == null) return;
            route(r, out);
        } catch (Exception e) {
            Log.w(Prefs.TAG, "request failed: " + e);
        }
    }

    private static Request parse(InputStream in) throws IOException {
        String line = readLine(in);
        if (line == null || line.isEmpty()) return null;
        String[] parts = line.split(" ");
        if (parts.length < 2) return null;
        Request r = new Request();
        r.method = parts[0].toUpperCase(Locale.US);
        String target = parts[1];
        int q = target.indexOf('?');
        r.path = decode(q >= 0 ? target.substring(0, q) : target);
        if (q >= 0) {
            for (String kv : target.substring(q + 1).split("&")) {
                int eq = kv.indexOf('=');
                if (eq > 0) r.query.put(decode(kv.substring(0, eq)), decode(kv.substring(eq + 1)));
            }
        }
        String h;
        while ((h = readLine(in)) != null && !h.isEmpty()) {
            int c = h.indexOf(':');
            if (c > 0) r.headers.put(h.substring(0, c).trim().toLowerCase(Locale.US), h.substring(c + 1).trim());
        }
        try { r.contentLength = Long.parseLong(r.headers.getOrDefault("content-length", "0")); }
        catch (NumberFormatException e) { r.contentLength = 0; }
        r.body = in;
        return r;
    }

    private void route(Request r, OutputStream out) throws IOException {
        if (r.path.equals("/") && r.method.equals("GET")) {
            send(out, 200, "text/html; charset=utf-8", readAsset("index.html"));
            return;
        }
        boolean api = r.path.startsWith("/api/");
        boolean thumb = r.path.startsWith("/thumb/");
        if (!api && !thumb) { sendText(out, 404, "not found"); return; }

        int auth = checkPin(r);
        if (auth != 200) { sendJson(out, auth, "{\"error\":\"" + (auth == 429 ? "too many tries" : "pin") + "\"}"); return; }

        if (r.path.equals("/api/photos") && r.method.equals("GET")) {
            sendJson(out, 200, listJson());
        } else if (r.path.startsWith("/api/photos/") && r.method.equals("PUT")) {
            upload(r, out);
        } else if (r.path.startsWith("/api/photos/") && r.method.equals("DELETE")) {
            File f = photoFile(r.path.substring("/api/photos/".length()));
            if (f == null || !f.exists()) { sendJson(out, 404, "{\"error\":\"not found\"}"); return; }
            boolean ok = f.delete();
            //noinspection ResultOfMethodCallIgnored
            new File(thumbs, f.getName() + ".jpg").delete();
            Log.i(Prefs.TAG, "deleted " + f.getName() + " via web");
            sendJson(out, ok ? 200 : 500, "{\"ok\":" + ok + "}");
        } else if (r.path.equals("/api/album") && r.method.equals("GET")) {
            sendJson(out, 200, albumJson());
        } else if (r.path.equals("/api/album") && r.method.equals("POST")) {
            saveAlbum(r, out);
        } else if (r.path.equals("/api/album/sync") && r.method.equals("POST")) {
            boolean started = AlbumSync.syncNow(ctx, "Sync now on the web page");
            sendJson(out, 200, "{\"started\":" + started + ",\"busy\":" + AlbumSync.isBusy() + "}");
        } else if (r.path.startsWith("/thumb/album/") && r.method.equals("GET")) {
            File f = safeChild(AlbumSync.dir(ctx), r.path.substring("/thumb/album/".length()));
            if (f == null || !f.exists()) { sendText(out, 404, "not found"); return; }
            byte[] jpg = thumbnail(f, "album_");
            if (jpg == null) { sendText(out, 415, "cannot read image"); return; }
            send(out, 200, "image/jpeg", jpg);
        } else if (thumb && r.method.equals("GET")) {
            File f = photoFile(r.path.substring("/thumb/".length()));
            if (f == null || !f.exists()) { sendText(out, 404, "not found"); return; }
            byte[] jpg = thumbnail(f, "");
            if (jpg == null) { sendText(out, 415, "cannot read image"); return; }
            send(out, 200, "image/jpeg", jpg);
        } else {
            sendText(out, 404, "not found");
        }
    }

    private synchronized int checkPin(Request r) {
        long now = System.currentTimeMillis();
        if (now < lockedUntil) return 429;
        String given = r.headers.get("x-pin");
        if (given == null) given = r.query.get("pin");
        if (prefs.pin().equals(given)) { badPins = 0; return 200; }
        if (given != null && ++badPins >= 10) { lockedUntil = now + 60_000; badPins = 0; }
        return 401;
    }

    private void upload(Request r, OutputStream out) throws IOException {
        if (r.contentLength <= 0 || r.contentLength > MAX_UPLOAD) {
            sendJson(out, 413, "{\"error\":\"empty or larger than 60 MB\"}");
            return;
        }
        String name = safeName(r.path.substring("/api/photos/".length()));
        if (name == null) { sendJson(out, 400, "{\"error\":\"unsupported file type\"}"); return; }
        File dest = unique(name);
        File tmp = new File(library.dir(), "." + dest.getName() + ".part");
        long left = r.contentLength;
        try (FileOutputStream fo = new FileOutputStream(tmp)) {
            byte[] buf = new byte[64 * 1024];
            while (left > 0) {
                int n = r.body.read(buf, 0, (int) Math.min(buf.length, left));
                if (n < 0) throw new IOException("upload cut short");
                fo.write(buf, 0, n);
                left -= n;
            }
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        }
        if (!tmp.renameTo(dest)) { sendJson(out, 500, "{\"error\":\"could not save\"}"); return; }
        Log.i(Prefs.TAG, "uploaded " + dest.getName() + " (" + r.contentLength / 1024 + " KB) via web");
        sendJson(out, 200, "{\"ok\":true,\"name\":\"" + json(dest.getName()) + "\"}");
    }

    private String listJson() {
        List<File> files = library.uploads();
        // Newest first, which is what people want to see after uploading.
        Collections.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        StringBuilder sb = new StringBuilder("{\"photos\":[");
        for (int i = 0; i < files.size(); i++) {
            File f = files.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"name\":\"").append(json(f.getName())).append("\",\"size\":").append(f.length())
                    .append(",\"modified\":").append(f.lastModified()).append('}');
        }
        long free = library.dir().getUsableSpace();
        String version = "";
        try { version = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName; } catch (Exception ignored) {}
        return sb.append("],\"freeBytes\":").append(free)
                .append(",\"version\":\"").append(json(version))
                .append("\",\"source\":\"").append(json(Links.SOURCE))
                .append("\",\"share\":\"").append(json(Links.SHARE))
                .append("\",\"support\":\"").append(json(Links.SUPPORT)).append("\"}").toString();
    }

    // ---------- shared album ----------

    private String albumJson() {
        List<File> files = library.album();
        Collections.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"url\":\"").append(json(prefs.albumUrl())).append("\",");
        sb.append("\"minutes\":").append(prefs.syncMinutes()).append(',');
        sb.append("\"choices\":[");
        for (int i = 0; i < Prefs.SYNC_MINUTES.length; i++) sb.append(i > 0 ? "," : "").append(Prefs.SYNC_MINUTES[i]);
        sb.append("],\"title\":\"").append(json(prefs.albumTitle())).append("\",");
        sb.append("\"status\":\"").append(json(prefs.albumStatus())).append("\",");
        sb.append("\"failed\":").append(prefs.albumFailed()).append(',');
        sb.append("\"lastOk\":").append(prefs.albumLastOk()).append(',');
        sb.append("\"lastAttempt\":").append(prefs.albumLastAttempt()).append(',');
        sb.append("\"busy\":").append(AlbumSync.isBusy()).append(',');
        sb.append("\"source\":\"").append(json(AlbumSync.sourceName(prefs.albumUrl()))).append("\",");
        sb.append("\"photos\":[");
        for (int i = 0; i < files.size(); i++) {
            sb.append(i > 0 ? "," : "").append('"').append(json(files.get(i).getName())).append('"');
        }
        return sb.append("]}").toString();
    }

    private void saveAlbum(Request r, OutputStream out) throws IOException {
        if (r.contentLength <= 0 || r.contentLength > 8192) { sendJson(out, 400, "{\"error\":\"bad request\"}"); return; }
        byte[] body = new byte[(int) r.contentLength];
        int got = 0;
        while (got < body.length) {
            int n = r.body.read(body, got, body.length - got);
            if (n < 0) break;
            got += n;
        }
        String url;
        int minutes;
        try {
            org.json.JSONObject o = new org.json.JSONObject(new String(body, 0, got, StandardCharsets.UTF_8));
            url = o.optString("url", "").trim();
            minutes = o.optInt("minutes", prefs.syncMinutes());
        } catch (Exception e) {
            sendJson(out, 400, "{\"error\":\"bad request\"}");
            return;
        }
        if (Prefs.indexOf(Prefs.SYNC_MINUTES, minutes, -1) < 0) minutes = 30;
        prefs.put("sync_min", minutes);

        if (url.isEmpty()) {
            if (!prefs.albumUrl().isEmpty()) AlbumSync.forget(ctx);
            Log.i(Prefs.TAG, "album link removed via web");
            sendJson(out, 200, "{\"ok\":true}");
            return;
        }
        if (!AlbumSync.validLink(url)) {
            sendJson(out, 400, "{\"error\":\"Paste a Google Photos or iCloud shared album link (https://photos.app.goo.gl/... or https://www.icloud.com/sharedalbum/#...)\"}");
            return;
        }
        if (!url.equals(prefs.albumUrl())) {
            // New album: drop the old one's copies, then fetch the new one straight away.
            if (!prefs.albumUrl().isEmpty()) AlbumSync.forget(ctx);
            prefs.put("album_url", url);
            prefs.edit().putString("album_status", "Waiting for first sync…").putBoolean("album_failed", false).apply();
            Log.i(Prefs.TAG, "album link set via web");
            AlbumSync.syncNow(ctx, "new album link");
        }
        sendJson(out, 200, "{\"ok\":true}");
    }

    private byte[] thumbnail(File f, String prefix) throws IOException {
        File cached = new File(thumbs, prefix + f.getName() + ".jpg");
        if (cached.exists() && cached.lastModified() >= f.lastModified()) return readFile(cached);
        Bitmap b = PhotoLibrary.decode(f, THUMB, THUMB);
        if (b == null) return null;
        float scale = (float) THUMB / Math.min(b.getWidth(), b.getHeight());
        if (scale < 1f) {
            Bitmap s = Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * scale), Math.round(b.getHeight() * scale), true);
            b.recycle();
            b = s;
        }
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, 80, bo);
        b.recycle();
        byte[] jpg = bo.toByteArray();
        try (FileOutputStream fo = new FileOutputStream(cached)) { fo.write(jpg); }
        return jpg;
    }

    // ---------- names ----------

    /** A file in the photo folder, or null if the name tries to escape it. */
    private File photoFile(String name) {
        return safeChild(library.dir(), name);
    }

    private static File safeChild(File dir, String name) {
        if (name.isEmpty() || name.contains("/") || name.contains("\\") || name.startsWith(".")) return null;
        return new File(dir, name);
    }

    private static String safeName(String raw) {
        String n = raw.replaceAll("[^A-Za-z0-9._ -]", "_").trim();
        while (n.startsWith(".")) n = n.substring(1);
        if (n.length() > 100) n = n.substring(n.length() - 100);
        String lower = n.toLowerCase(Locale.US);
        boolean ok = lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")
                || lower.endsWith(".webp") || lower.endsWith(".heic") || lower.endsWith(".heif");
        return ok && n.length() > 4 ? n : null;
    }

    private File unique(String name) {
        File f = new File(library.dir(), name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String base = name.substring(0, dot), ext = name.substring(dot);
        for (int i = 2; ; i++) {
            f = new File(library.dir(), base + "-" + i + ext);
            if (!f.exists()) return f;
        }
    }

    // ---------- low-level helpers ----------

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 8192) throw new IOException("header too long");
        }
        if (c == -1 && b.size() == 0) return null;
        return b.toString("ISO-8859-1");
    }

    private static String decode(String s) {
        try { return URLDecoder.decode(s.replace("+", "%2B"), "UTF-8"); } catch (Exception e) { return s; }
    }

    private static String json(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private byte[] readAsset(String name) throws IOException {
        try (InputStream in = ctx.getAssets().open(name)) { return readAll(in); }
    }

    private static byte[] readFile(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) { return readAll(in); }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return b.toByteArray();
    }

    private static void sendText(OutputStream out, int code, String text) throws IOException {
        send(out, code, "text/plain; charset=utf-8", text.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendJson(OutputStream out, int code, String json) throws IOException {
        send(out, code, "application/json", json.getBytes(StandardCharsets.UTF_8));
    }

    private static void send(OutputStream out, int code, String type, byte[] body) throws IOException {
        String head = "HTTP/1.1 " + code + " " + reason(code) + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 404: return "Not Found";
            case 413: return "Payload Too Large";
            case 415: return "Unsupported Media Type";
            case 429: return "Too Many Requests";
            default: return "Error";
        }
    }
}
