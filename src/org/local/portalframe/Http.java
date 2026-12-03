package org.local.portalframe;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Small HTTP helpers for album sources: fetch a page, post JSON, download a photo. */
final class Http {
    static final String UA =
            "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";
    private static final int MAX_TEXT = 20 * 1024 * 1024;
    private static final long MAX_PHOTO = 30L * 1024 * 1024;

    private Http() {}

    /** A finished request: status, the redirect-relevant headers, and the body as text. */
    static final class Response {
        int code;
        String body = "";
        private HttpURLConnection conn;
        String header(String name) { return conn.getHeaderField(name); }
    }

    private static HttpURLConnection connect(String url) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(20_000);
        h.setReadTimeout(30_000);
        h.setInstanceFollowRedirects(true);
        h.setRequestProperty("User-Agent", UA);
        h.setRequestProperty("Accept-Language", "en");
        return h;
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection h = connect(url);
        int code = h.getResponseCode();
        if (code != 200) { h.disconnect(); throw new IOException("HTTP " + code); }
        return h;
    }

    static String fetchText(String url) throws IOException {
        HttpURLConnection h = open(url);
        try (InputStream in = h.getInputStream()) {
            return readText(in);
        } finally {
            h.disconnect();
        }
    }

    /**
     * POST a JSON body and return whatever comes back, without treating non-200 as an error,
     * so callers can handle service-specific codes (iCloud answers 330 with a new host).
     */
    static Response postJson(String url, String json) throws IOException {
        HttpURLConnection h = connect(url);
        h.setInstanceFollowRedirects(false);
        h.setDoOutput(true);
        h.setRequestMethod("POST");
        h.setRequestProperty("Content-Type", "text/plain");
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        h.setFixedLengthStreamingMode(body.length);
        try (OutputStream out = h.getOutputStream()) { out.write(body); }
        Response r = new Response();
        r.conn = h;
        r.code = h.getResponseCode();
        InputStream in = r.code >= 400 ? h.getErrorStream() : h.getInputStream();
        if (in != null) try (InputStream s = in) { r.body = readText(s); }
        h.disconnect();
        return r;
    }

    static void download(String url, File dest) throws IOException {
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
                if (total > MAX_PHOTO) throw new IOException("photo too large");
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

    private static String readText(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[32 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            b.write(buf, 0, n);
            if (b.size() > MAX_TEXT) throw new IOException("response too large");
        }
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }
}
