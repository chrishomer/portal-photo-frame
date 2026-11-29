package org.local.portalframe;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.Locale;

/**
 * Presence detection from three sources:
 *  - front camera: tiny 32x24 grayscale frames, ~4 per second, compared with the previous one
 *  - light sensor: a sudden jump (lamp on/off, someone casting a shadow up close)
 *  - accelerometer: a bump or someone picking the Portal up
 * Nothing is recorded or stored; each frame is reduced to 768 numbers and thrown away.
 */
final class MotionDetector implements SensorEventListener {
    interface Listener {
        void onMotion(String source);
        void onLux(float lux);
    }

    private static final int GRID_W = 32, GRID_H = 24;
    private static final long FRAME_INTERVAL_MS = 250;
    private static final long CAMERA_RETRY_MS = 30_000;

    private final Context ctx;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final float threshold;
    private final boolean useCamera;

    private HandlerThread thread;
    private Handler bg;
    private SensorManager sensors;
    private CameraDevice camera;
    private ImageReader reader;
    private byte[] prevFrame;
    private long lastFrameAt;
    private int settleFrames;
    private float lastLux = -1;
    private float[] lastAccel;
    private volatile boolean running;

    MotionDetector(Context c, Listener l, float threshold, boolean useCamera) {
        ctx = c.getApplicationContext();
        listener = l;
        this.threshold = threshold;
        this.useCamera = useCamera;
    }

    void start() {
        if (running) return;
        running = true;
        thread = new HandlerThread("motion");
        thread.start();
        bg = new Handler(thread.getLooper());

        sensors = ctx.getSystemService(SensorManager.class);
        Sensor light = sensors.getDefaultSensor(Sensor.TYPE_LIGHT);
        Sensor accel = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (light != null) sensors.registerListener(this, light, SensorManager.SENSOR_DELAY_NORMAL, bg);
        if (accel != null) sensors.registerListener(this, accel, SensorManager.SENSOR_DELAY_NORMAL, bg);

        if (useCamera) bg.post(this::openCamera);
    }

    void stop() {
        running = false;
        if (sensors != null) sensors.unregisterListener(this);
        if (bg != null) {
            bg.removeCallbacksAndMessages(null);
            bg.post(this::closeCamera);
        }
        if (thread != null) thread.quitSafely();
    }

    // ---------- camera ----------

    private void openCamera() {
        if (!running) return;
        if (ctx.checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            Log.w(Prefs.TAG, "camera permission missing; motion uses sensors only");
            return;
        }
        try {
            CameraManager cm = ctx.getSystemService(CameraManager.class);
            String[] ids = cm.getCameraIdList();
            if (ids.length == 0) { Log.w(Prefs.TAG, "no camera"); return; }
            reader = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 2);
            reader.setOnImageAvailableListener(this::onFrame, bg);
            prevFrame = null;
            settleFrames = 8; // ignore auto-exposure settling right after opening
            cm.openCamera(ids[0], new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice dev) {
                    if (!running) { dev.close(); return; }
                    camera = dev;
                    startCapture(dev);
                }
                @Override public void onDisconnected(CameraDevice dev) {
                    Log.i(Prefs.TAG, "camera taken by another app; retrying later");
                    closeCamera();
                    retryCamera();
                }
                @Override public void onError(CameraDevice dev, int error) {
                    Log.w(Prefs.TAG, "camera error " + error);
                    closeCamera();
                    retryCamera();
                }
            }, bg);
        } catch (Exception e) {
            Log.w(Prefs.TAG, "camera open failed: " + e);
            closeCamera();
            retryCamera();
        }
    }

    private void startCapture(CameraDevice dev) {
        try {
            final CaptureRequest.Builder rb = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            rb.addTarget(reader.getSurface());
            dev.createCaptureSession(Collections.singletonList(reader.getSurface()),
                    new CameraCaptureSession.StateCallback() {
                        @Override public void onConfigured(CameraCaptureSession s) {
                            try {
                                s.setRepeatingRequest(rb.build(), null, bg);
                                Log.i(Prefs.TAG, "camera motion detection running");
                            } catch (Exception e) {
                                Log.w(Prefs.TAG, "camera capture failed: " + e);
                            }
                        }
                        @Override public void onConfigureFailed(CameraCaptureSession s) {
                            Log.w(Prefs.TAG, "camera session failed");
                            closeCamera();
                            retryCamera();
                        }
                    }, bg);
        } catch (Exception e) {
            Log.w(Prefs.TAG, "camera session error: " + e);
            closeCamera();
            retryCamera();
        }
    }

    private void retryCamera() {
        if (running && bg != null) bg.postDelayed(this::openCamera, CAMERA_RETRY_MS);
    }

    private void closeCamera() {
        if (camera != null) { try { camera.close(); } catch (Exception ignored) {} camera = null; }
        if (reader != null) { try { reader.close(); } catch (Exception ignored) {} reader = null; }
    }

    private void onFrame(ImageReader r) {
        Image img;
        try { img = r.acquireLatestImage(); } catch (Exception e) { return; }
        if (img == null) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastFrameAt < FRAME_INTERVAL_MS) { img.close(); return; }
        lastFrameAt = now;
        byte[] frame = shrink(img);
        img.close();
        if (prevFrame != null) {
            float score = meanDiff(prevFrame, frame);
            if (settleFrames > 0) {
                settleFrames--;
            } else if (score >= threshold) {
                final String why = String.format(Locale.US, "camera (%.1f)", score);
                main.post(() -> listener.onMotion(why));
            }
        }
        prevFrame = frame;
    }

    private static byte[] shrink(Image img) {
        Image.Plane p = img.getPlanes()[0];
        ByteBuffer buf = p.getBuffer();
        int rs = p.getRowStride(), ps = p.getPixelStride(), w = img.getWidth(), h = img.getHeight();
        byte[] out = new byte[GRID_W * GRID_H];
        for (int y = 0; y < GRID_H; y++) {
            int sy = y * h / GRID_H;
            for (int x = 0; x < GRID_W; x++) out[y * GRID_W + x] = buf.get(sy * rs + (x * w / GRID_W) * ps);
        }
        return out;
    }

    private static float meanDiff(byte[] a, byte[] b) {
        long sum = 0;
        for (int i = 0; i < a.length; i++) sum += Math.abs((a[i] & 0xFF) - (b[i] & 0xFF));
        return (float) sum / a.length;
    }

    // ---------- sensors ----------

    @Override
    public void onSensorChanged(SensorEvent e) {
        if (e.sensor.getType() == Sensor.TYPE_LIGHT) {
            final float lux = e.values[0];
            if (lastLux >= 0 && Math.abs(lux - lastLux) > Math.max(30f, lastLux * 0.5f)) {
                final String why = String.format(Locale.US, "light %.0f->%.0f", lastLux, lux);
                main.post(() -> listener.onMotion(why));
            }
            lastLux = lux;
            main.post(() -> listener.onLux(lux));
        } else if (e.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
            float[] v = e.values.clone();
            if (lastAccel != null) {
                float d = Math.abs(v[0] - lastAccel[0]) + Math.abs(v[1] - lastAccel[1]) + Math.abs(v[2] - lastAccel[2]);
                if (d > 1.5f) main.post(() -> listener.onMotion("bump"));
            }
            lastAccel = v;
        }
    }

    @Override public void onAccuracyChanged(Sensor s, int a) {}
}
