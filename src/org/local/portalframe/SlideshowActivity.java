package org.local.portalframe;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen slideshow.
 *  - cross-fade between photos with a slow pan and zoom
 *  - blurred copy of the photo behind it, so nothing is letterboxed in black
 *  - clock and date in the corner
 *  - no motion for N minutes (or a dark room) -> fade to black and turn the backlight down
 *  - motion, a bump or a light change -> wake up again
 *  - a tap while awake closes the slideshow and returns to the Portal home screen
 */
public class SlideshowActivity extends Activity implements MotionDetector.Listener {
    private static final long FADE_MS = 1500;
    private static final long SLEEP_FADE_MS = 2000;
    private static final long CHECK_MS = 5000;
    private static final float DARK_LUX = 10f;         // at or below: the room counts as dark
    private static final float LIGHTS_ON_LUX = 20f;    // above: lights are back on, wake from a dark sleep
    private static final long DARK_SECONDS_BEFORE_SLEEP = 60;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final Random random = new Random();

    private Prefs prefs;
    private PhotoLibrary library;
    private MotionDetector motion;

    private FrameLayout[] slides = new FrameLayout[2];
    private ImageView[] backs = new ImageView[2];
    private ImageView[] photos = new ImageView[2];
    private int current = -1;
    private int shownShape = PhotoLibrary.ANY;   // shape of the photo on screen
    private TextView clock, date, message;
    /** "Install update" button, shown only while a downloaded update is waiting. */
    private TextView updateButton;
    private View sleepCover;
    private int screenW, screenH;

    private boolean asleep;
    private boolean resumePending = true;  // first photo: the one that was on screen last time
    private boolean decoding;              // a photo is being prepared
    private int swipeDir;                  // for the next transition: +1 new photo from the right, -1 from the left
    private float downX, downY;
    private boolean dragging;
    private boolean moved;                 // the finger moved: never a tap
    private android.view.VelocityTracker velocity;
    private boolean asleepForDark;
    private long lastMotionAt;
    private long darkSince = -1;

    private final Runnable nextSlide = this::showNext;
    private final Runnable tickClock = new Runnable() {
        @Override public void run() {
            Date now = new Date();
            clock.setText(new SimpleDateFormat("H:mm", Locale.getDefault()).format(now));
            date.setText(new SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(now));
            showUpdateButton();
            handler.postDelayed(this, 15_000);
        }
    };
    private final Runnable checkSleep = new Runnable() {
        @Override public void run() {
            long now = SystemClock.elapsedRealtime();
            int sleepMin = prefs.sleepMinutes();
            boolean idleTooLong = prefs.motionEnabled() && sleepMin > 0 && now - lastMotionAt > sleepMin * 60_000L;
            boolean darkTooLong = prefs.darkSleep() && darkSince > 0 && now - darkSince > DARK_SECONDS_BEFORE_SLEEP * 1000;
            if (!asleep && (idleTooLong || darkTooLong)) {
                asleepForDark = darkTooLong;
                goToSleep(darkTooLong ? "room is dark" : "no motion for " + sleepMin + " min");
            }
            handler.postDelayed(this, CHECK_MS);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        library = new PhotoLibrary(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        readScreenSize();
        buildViews();
        lastMotionAt = SystemClock.elapsedRealtime();
    }

    private void readScreenSize() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        screenW = dm.widthPixels;
        screenH = dm.heightPixels;
    }

    /** Portal turned between portrait and landscape: keep going, just re-lay out (no restart). */
    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        readScreenSize();
        hideSystemBars();
        Log.i(Prefs.TAG, "rotated to " + screenW + "x" + screenH);
        // The photo on screen no longer suits the new orientation: switch to one that does now.
        if (!asleep && prefs.matchOrientation() && shownShape != PhotoLibrary.ANY && shownShape != wantedShape()) {
            handler.removeCallbacks(nextSlide);
            handler.post(nextSlide);
        }
    }

    private int wantedShape() {
        if (!prefs.matchOrientation()) return PhotoLibrary.ANY;
        return screenW > screenH ? PhotoLibrary.LANDSCAPE : PhotoLibrary.PORTRAIT;
    }

    private void buildViews() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        for (int i = 0; i < 2; i++) {
            FrameLayout slide = new FrameLayout(this);
            ImageView back = new ImageView(this);
            back.setScaleType(ImageView.ScaleType.CENTER_CROP);
            back.setColorFilter(0x88000000, PorterDuff.Mode.SRC_ATOP);
            ImageView photo = new ImageView(this);
            photo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            slide.addView(back, match());
            slide.addView(photo, match());
            slide.setAlpha(0f);
            root.addView(slide, match());
            slides[i] = slide;
            backs[i] = back;
            photos[i] = photo;
        }

        LinearLayout clockBox = new LinearLayout(this);
        clockBox.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(28);
        clockBox.setPadding(pad, pad, pad, pad);
        clock = label(64);
        date = label(22);
        clockBox.addView(clock);
        clockBox.addView(date);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        root.addView(clockBox, clp);
        clockBox.setVisibility(prefs.showClock() ? View.VISIBLE : View.GONE);

        message = label(22);
        message.setGravity(Gravity.CENTER);
        message.setPadding(pad, pad, pad, pad);
        message.setVisibility(View.GONE);
        root.addView(message, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));

        // Tapping this starts the update (Android then asks to confirm); taps elsewhere still close.
        updateButton = label(20);
        updateButton.setPadding(dp(22), dp(12), dp(22), dp(12));
        android.graphics.drawable.GradientDrawable pill = new android.graphics.drawable.GradientDrawable();
        pill.setColor(0xCC1A73E8);
        pill.setCornerRadius(dp(28));
        updateButton.setBackground(pill);
        updateButton.setShadowLayer(0, 0, 0, 0);
        updateButton.setVisibility(View.GONE);
        updateButton.setOnClickListener(v -> {
            Log.i(Prefs.TAG, "update tapped on the slideshow");
            Updater.install(this);
        });
        FrameLayout.LayoutParams ulp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        ulp.setMargins(dp(24), dp(24), dp(24), dp(24));
        root.addView(updateButton, ulp);

        sleepCover = new View(this);
        sleepCover.setBackgroundColor(Color.BLACK);
        sleepCover.setAlpha(0f);
        sleepCover.setVisibility(View.GONE);
        root.addView(sleepCover, match());

        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemBars();
        handler.post(tickClock);
        handler.postDelayed(checkSleep, CHECK_MS);
        if (!asleep) handler.post(nextSlide);
        motion = new MotionDetector(this, this,
                Prefs.SENSITIVITY_THRESHOLD[Math.min(prefs.sensitivity(), 2)], prefs.motionEnabled());
        motion.start();
        Log.i(Prefs.TAG, "slideshow started, " + library.count() + " photos");
        prefs.edit().putLong("slideshow_started", System.currentTimeMillis()).apply();
        // Pick up album changes when the frame comes on, without waiting for the next interval.
        AlbumSync.syncIfOlderThan(this, 10 * 60_000L, "slideshow started");
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacksAndMessages(null);
        if (motion != null) motion.stop();
        motion = null;
        // Leaving the slideshow (touch, call, Home): we are done until the next idle.
        if (!isChangingConfigurations()) finish();
    }

    @Override
    protected void onDestroy() {
        decoder.shutdownNow();
        super.onDestroy();
    }

    // ---------- slides ----------

    private void showNext() { show(0); }

    /** step 0: automatic (or resuming where the frame stopped), +1: swiped to the next photo, -1: swiped back. */
    private void show(final int step) {
        handler.removeCallbacks(nextSlide);
        final int want = wantedShape();
        final boolean shuffle = prefs.shuffle();
        final boolean resume = resumePending && step == 0;
        resumePending = false;
        decoding = true;
        decoder.execute(() -> {
            // Picking reads photo headers to know their shape, so it runs off the main thread.
            File pickedFile;
            if (step < 0) {
                pickedFile = library.previous();
            } else {
                pickedFile = resume ? library.current() : null;
                if (pickedFile != null && want != PhotoLibrary.ANY) {
                    int s = library.shape(pickedFile);
                    if (s != PhotoLibrary.ANY && s != want) pickedFile = null;
                }
                if (pickedFile == null) pickedFile = library.next(shuffle, want);
                else Log.i(Prefs.TAG, "resuming at " + pickedFile.getName());
            }
            final File f = pickedFile;
            if (f == null && step < 0) {
                // Already at the first photo: spring back.
                handler.post(() -> {
                    decoding = false;
                    if (isFinishing()) return;
                    if (current >= 0) slides[current].animate().translationX(0).setDuration(250).start();
                    handler.postDelayed(nextSlide, prefs.slideSeconds() * 1000L);
                });
                return;
            }
            if (f == null) {
                handler.post(() -> {
                    decoding = false;
                    if (isFinishing()) return;
                    String addr = WebServer.address(this);
                    message.setText("No photos yet.\n\n" + (addr == null
                            ? "Connect the Portal to Wi-Fi to add photos."
                            : "Add photos from a browser:\n" + addr));
                    message.setVisibility(View.VISIBLE);
                    handler.postDelayed(nextSlide, 10_000);
                });
                return;
            }
            final int shape = library.shape(f);
            Bitmap photo = null, back = null;
            try {
                // Decode for the long side in both directions so the photo stays sharp if the
                // Portal is turned while it is on screen.
                int longSide = Math.max(screenW, screenH);
                photo = PhotoLibrary.decode(f, longSide, longSide);
                if (photo != null) back = PhotoLibrary.backdrop(photo);
            } catch (Throwable t) {
                Log.w(Prefs.TAG, "could not decode " + f.getName() + ": " + t);
            }
            final Bitmap p = photo, bk = back;
            handler.post(() -> {
                decoding = false;
                if (isFinishing()) return;
                if (p == null) { handler.postDelayed(nextSlide, 500); return; }
                message.setVisibility(View.GONE);
                shownShape = shape;
                swipeDir = step;
                crossFadeTo(p, bk);
                swipeDir = 0;
                handler.postDelayed(nextSlide, prefs.slideSeconds() * 1000L);
            });
        });
    }

    private void crossFadeTo(Bitmap photo, Bitmap back) {
        int next = current < 0 ? 0 : 1 - current;
        final int old = current;

        ImageView pv = photos[next];
        pv.setImageBitmap(photo);
        backs[next].setImageBitmap(back);

        // Slow pan and zoom across the slide's whole time on screen.
        pv.animate().cancel();
        if (prefs.kenBurns()) {
            long dur = prefs.slideSeconds() * 1000L + FADE_MS * 2;
            float start = 1.0f, end = 1.08f;
            if (random.nextBoolean()) { start = 1.08f; end = 1.0f; }
            float dx = (random.nextFloat() - 0.5f) * screenW * 0.04f;
            float dy = (random.nextFloat() - 0.5f) * screenH * 0.04f;
            pv.setScaleX(start); pv.setScaleY(start);
            pv.setTranslationX(-dx); pv.setTranslationY(-dy);
            pv.animate().scaleX(end).scaleY(end).translationX(dx).translationY(dy)
                    .setDuration(dur).setInterpolator(new LinearInterpolator()).start();
        } else {
            pv.setScaleX(1f); pv.setScaleY(1f);
            pv.setTranslationX(0f); pv.setTranslationY(0f);
        }

        slides[next].bringToFront();
        ((View) clock.getParent()).bringToFront();
        message.bringToFront();
        sleepCover.bringToFront();

        transition(old, next);
        current = next;
    }

    // ---------- transitions ----------

    private static final int T_FADE = 1, T_SLIDE = 2, T_PUSH = 3, T_ZOOM = 4, T_BLACK = 5,
            T_FLIP = 6, T_WIPE = 7, T_CIRCLE = 8;
    private int lastStyle;
    private android.animation.Animator running;

    private int pickStyle() {
        int t = prefs.transition();
        if (t > 0 && t < Prefs.TRANSITION_NAMES.length) return t;
        int n = Prefs.TRANSITION_NAMES.length - 1;     // styles 1..n
        int s;
        do { s = 1 + random.nextInt(n); } while (s == lastStyle && n > 1);
        return s;
    }

    private static void reset(View v) {
        v.animate().cancel();
        v.setAlpha(1f);
        v.setTranslationX(0f); v.setTranslationY(0f);
        v.setScaleX(1f); v.setScaleY(1f);
        v.setRotationY(0f);
        v.setClipBounds(null);
    }

    /** Bring slide {@code next} in over slide {@code old} (-1 for the very first photo). */
    private void transition(final int old, final int next) {
        if (running != null) { running.cancel(); running = null; }
        final View in = slides[next];
        final View out = old >= 0 ? slides[old] : null;
        // A swipe carries on from where the finger left the photo.
        final boolean swipe = swipeDir != 0 && out != null;
        final float outX = out != null ? out.getTranslationX() : 0f;
        reset(in);
        if (out != null) reset(out);
        if (swipe) out.setTranslationX(outX);

        final Runnable done = () -> {
            if (out == null) return;
            reset(out);
            out.setAlpha(0f);
            photos[old].setImageDrawable(null);
            backs[old].setImageDrawable(null);
        };

        if (!prefs.transitionsOn() && !swipe) { done.run(); return; }

        // The first photo after waking always just fades in from black; a swipe always pushes.
        int style = swipe ? T_PUSH : out == null ? T_FADE : pickStyle();
        lastStyle = style;
        Log.i(Prefs.TAG, "transition: " + Prefs.TRANSITION_NAMES[style]);
        int w = in.getWidth() > 0 ? in.getWidth() : screenW;
        int h = in.getHeight() > 0 ? in.getHeight() : screenH;
        android.view.animation.Interpolator ease = new android.view.animation.DecelerateInterpolator(1.6f);
        android.view.animation.Interpolator smooth = new android.view.animation.AccelerateDecelerateInterpolator();
        // Direction for slide / push / wipe: 0 from right, 1 from left, 2 from bottom, 3 from top.
        int dir = random.nextInt(4);
        float fx = dir == 0 ? 1 : dir == 1 ? -1 : 0, fy = dir == 2 ? 1 : dir == 3 ? -1 : 0;
        if (swipe) { fx = swipeDir; fy = 0; }

        switch (style) {
            case T_SLIDE:
                in.setTranslationX(fx * w); in.setTranslationY(fy * h);
                in.animate().translationX(0).translationY(0).setDuration(1100)
                        .setInterpolator(ease).withEndAction(done).start();
                break;
            case T_PUSH: {
                long ms = swipe ? 380 : 1100;
                android.view.animation.Interpolator ip = swipe ? ease : smooth;
                in.setTranslationX(outX + fx * w); in.setTranslationY(fy * h);
                out.animate().translationX(-fx * w).translationY(-fy * h).setDuration(ms)
                        .setInterpolator(ip).start();
                in.animate().translationX(0).translationY(0).setDuration(ms)
                        .setInterpolator(ip).withEndAction(done).start();
                break;
            }
            case T_ZOOM:
                in.setAlpha(0f); in.setScaleX(1.3f); in.setScaleY(1.3f);
                out.animate().scaleX(0.92f).scaleY(0.92f).setDuration(1400).setInterpolator(ease).start();
                in.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(1400)
                        .setInterpolator(ease).withEndAction(done).start();
                break;
            case T_BLACK:
                in.setAlpha(0f);
                out.animate().alpha(0f).setDuration(800).setInterpolator(smooth).withEndAction(() ->
                        in.animate().alpha(1f).setDuration(900).setInterpolator(smooth).withEndAction(done).start()
                ).start();
                break;
            case T_FLIP: {
                float cam = 12000 * getResources().getDisplayMetrics().density;
                in.setCameraDistance(cam); out.setCameraDistance(cam);
                final float sign = random.nextBoolean() ? 1 : -1;
                in.setAlpha(0f);
                out.animate().rotationY(90 * sign).setDuration(450)
                        .setInterpolator(new android.view.animation.AccelerateInterpolator()).withEndAction(() -> {
                            out.setAlpha(0f);
                            in.setRotationY(-90 * sign);
                            in.setAlpha(1f);
                            in.animate().rotationY(0).setDuration(450).setInterpolator(ease)
                                    .withEndAction(done).start();
                        }).start();
                break;
            }
            case T_WIPE: {
                final int d = dir;
                final android.graphics.Rect clip = new android.graphics.Rect();
                android.animation.ValueAnimator va = android.animation.ValueAnimator.ofFloat(0f, 1f);
                va.setDuration(1200);
                va.setInterpolator(smooth);
                va.addUpdateListener(a -> {
                    float f = (float) a.getAnimatedValue();
                    if (d == 0)      clip.set((int) (w * (1 - f)), 0, w, h);   // from right
                    else if (d == 1) clip.set(0, 0, (int) (w * f), h);         // from left
                    else if (d == 2) clip.set(0, (int) (h * (1 - f)), w, h);   // from bottom
                    else             clip.set(0, 0, w, (int) (h * f));         // from top
                    in.setClipBounds(clip);
                });
                va.addListener(endListener(() -> { in.setClipBounds(null); done.run(); }));
                in.setClipBounds(new android.graphics.Rect(0, 0, 0, 0));
                running = va;
                va.start();
                break;
            }
            case T_CIRCLE: {
                float r = (float) Math.hypot(w, h) / 2f + 2;
                android.animation.Animator a = android.view.ViewAnimationUtils
                        .createCircularReveal(in, w / 2, h / 2, 0f, r);
                a.setDuration(1300);
                a.setInterpolator(smooth);
                a.addListener(endListener(done));
                running = a;
                a.start();
                break;
            }
            case T_FADE:
            default:
                in.setAlpha(0f);
                in.animate().alpha(1f).setDuration(FADE_MS).setInterpolator(smooth).withEndAction(done).start();
                break;
        }
    }

    /** Ends a running transition at once: the current slide in place, the other one hidden. */
    private void settleTransition() {
        if (running != null) { running.cancel(); running = null; }
        for (int i = 0; i < 2; i++) {
            reset(slides[i]);
            if (i != current) slides[i].setAlpha(0f);
        }
    }

    /** Runs {@code r} once when the animation finishes normally (not when it is cancelled). */
    private static android.animation.AnimatorListenerAdapter endListener(final Runnable r) {
        return new android.animation.AnimatorListenerAdapter() {
            boolean cancelled;
            @Override public void onAnimationCancel(android.animation.Animator a) { cancelled = true; }
            @Override public void onAnimationEnd(android.animation.Animator a) { if (!cancelled) r.run(); }
        };
    }

    // ---------- sleep / wake ----------

    private void goToSleep(String why) {
        asleep = true;
        Log.i(Prefs.TAG, "sleeping: " + why);
        handler.removeCallbacks(nextSlide);
        sleepCover.setVisibility(View.VISIBLE);
        sleepCover.bringToFront();
        sleepCover.animate().alpha(1f).setDuration(SLEEP_FADE_MS).withEndAction(() -> setBacklight(0f)).start();
    }

    private void wakeUp(String why) {
        if (!asleep) return;
        asleep = false;
        asleepForDark = false;
        darkSince = -1;
        Log.i(Prefs.TAG, "waking: " + why);
        setBacklight(-1f);
        sleepCover.animate().alpha(0f).setDuration(SLEEP_FADE_MS / 2)
                .withEndAction(() -> sleepCover.setVisibility(View.GONE)).start();
        handler.removeCallbacks(nextSlide);
        handler.post(nextSlide);
    }

    /** 0 = backlight as low as it goes; -1 = back to the Portal's own brightness. */
    private void setBacklight(float level) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = level < 0 ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE : level;
        getWindow().setAttributes(lp);
    }

    @Override
    public void onMotion(String source) {
        lastMotionAt = SystemClock.elapsedRealtime();
        if (asleep) wakeUp(source);
    }

    @Override
    public void onLux(float lux) {
        if (lux <= DARK_LUX) {
            if (darkSince < 0) darkSince = SystemClock.elapsedRealtime();
        } else {
            darkSince = -1;
        }
        if (asleep && asleepForDark && lux > LIGHTS_ON_LUX) {
            lastMotionAt = SystemClock.elapsedRealtime();
            wakeUp(String.format(Locale.US, "lights on (%.0f lux)", lux));
        }
    }

    private static final long HOLD_FOR_SETTINGS_MS = 800;

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX(); downY = e.getY();
                dragging = false;
                moved = false;
                if (velocity != null) velocity.recycle();
                velocity = android.view.VelocityTracker.obtain();
                velocity.addMovement(e);
                return true;

            case MotionEvent.ACTION_MOVE: {
                if (velocity != null) velocity.addMovement(e);
                float dx = e.getX() - downX, dy = e.getY() - downY;
                int slop = android.view.ViewConfiguration.get(this).getScaledTouchSlop();
                if (Math.abs(dx) > slop || Math.abs(dy) > slop) moved = true;
                if (!dragging && !asleep && current >= 0 && !decoding
                        && Math.abs(dx) > slop * 2 && Math.abs(dx) > Math.abs(dy)) {
                    dragging = true;
                    handler.removeCallbacks(nextSlide);
                    settleTransition();             // swiping mid-transition: jump to its end
                    downX = e.getX() - (dx > 0 ? slop * 2 : -slop * 2);   // no jump when the drag starts
                }
                if (dragging) slides[current].setTranslationX(e.getX() - downX);
                return true;
            }

            case MotionEvent.ACTION_CANCEL:
                if (dragging && current >= 0) slides[current].animate().translationX(0).setDuration(250).start();
                dragging = false;
                return true;

            case MotionEvent.ACTION_UP:
                lastMotionAt = SystemClock.elapsedRealtime();
                if (dragging) {
                    dragging = false;
                    float dx = e.getX() - downX, vx = 0;
                    if (velocity != null) {
                        velocity.addMovement(e);
                        velocity.computeCurrentVelocity(1000);
                        vx = velocity.getXVelocity();
                    }
                    float min = getResources().getDisplayMetrics().density * 600;
                    boolean flung = Math.abs(vx) > min && Math.signum(vx) == Math.signum(dx);
                    if (Math.abs(dx) > screenW * 0.18f || flung) {
                        Log.i(Prefs.TAG, dx < 0 ? "swiped to next photo" : "swiped to previous photo");
                        show(dx < 0 ? 1 : -1);
                    } else {
                        slides[current].animate().translationX(0).setDuration(250).start();
                        handler.postDelayed(nextSlide, prefs.slideSeconds() * 1000L);
                    }
                    return true;
                }
                if (asleep) {
                    wakeUp("touch");
                } else if (moved) {
                    // A swipe that could not take hold (e.g. photo still loading): ignore, don't close.
                    Log.i(Prefs.TAG, "swipe ignored while a photo was loading");
                } else if (e.getEventTime() - e.getDownTime() >= HOLD_FOR_SETTINGS_MS) {
                    // Press and hold: open the settings (the Portal may not list sideloaded apps).
                    Log.i(Prefs.TAG, "settings opened by press and hold");
                    startActivity(new android.content.Intent(this, SettingsActivity.class)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
                    finish();
                } else {
                    Log.i(Prefs.TAG, "closed by touch");
                    finish();
                }
                return true;
        }
        return true;
    }

    // ---------- helpers ----------

    private void hideSystemBars() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    private void showUpdateButton() {
        boolean ready = Updater.ready(this);
        if (ready) updateButton.setText("Update ready \u00b7 tap to install " + Updater.readyName(this));
        updateButton.setVisibility(ready ? View.VISIBLE : View.GONE);
    }

    private TextView label(float sp) {
        TextView t = new TextView(this);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setShadowLayer(dp(6), 0, dp(1), 0xCC000000);
        return t;
    }

    private FrameLayout.LayoutParams match() { return new FrameLayout.LayoutParams(-1, -1); }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }
}
