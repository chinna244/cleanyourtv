package com.gathin.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;


/**
 * Sends the remote's Home button to this launcher on remotes that emit KEYCODE_ALL_APPS for Home
 * (Xiaomi sticks and boxes). Android TV 9 routes that key only to the system-image launcher, so once
 * the stock launcher is disabled the button does nothing. Every other key passes through untouched.
 *
 * Fire OS keeps Home for its own launcher (protected package, set-home-activity ignored) and handles
 * the remote's Home before this service sees it. So on Fire TV the service watches Amazon's launcher
 * instead: whenever Amazon's own home tab is on screen (boot, Home from an app or from the Appstore,
 * which Fire OS hosts in the same activity) it sends the user back here. Amazon's Settings and
 * Appstore tabs are left alone.
 *
 * With READ_LOGS it also watches the system log for the HOME start Fire OS logs as it acts on the press,
 * a few hundred ms before Amazon's home sends its window event, and leaves from there.
 *
 * Enable over adb:
 *   pm grant com.gathin.tvhome android.permission.READ_LOGS   (optional; before enabling the service)
 *   settings put secure enabled_accessibility_services com.gathin.tvhome/.HomeKeyService
 *   settings put secure accessibility_enabled 1
 */
public class HomeKeyService extends AccessibilityService {

    private static final String FIRE_LAUNCHER = "com.amazon.tv.launcher";
    /** Nav tab only Amazon's own home shows; its Appstore tab has apps_* tabs instead. */
    private static final String FIRE_HOME_TAB = "nav-tab-movies_and_tv_home_tab";
    /** Lets Amazon's launcher settle (and an animation finish) before looking at it. */
    private static final long CHECK_DELAY_MS = 150;
    /** Apps whose screens Fire OS shows inside its own launcher (the Appstore); AppAdapter adds them as tiles. */
    static final String[] AMAZON_HOME_HOSTED = {"com.amazon.venezia"};
    /** Opening the Appstore shows Amazon's home tab for a moment before the store tab. */
    private static final long GRACE_MS = 4000;
    /** While Amazon's launcher is in front, how often to look again. A look takes a few ms. */
    private static final long POLL_MS = 200;
    private static volatile long graceUntil;

    /** Fire OS AirPlay: its activities need an Amazon permission; MainActivity opens it by broadcast instead. */
    static final String FIRE_AIRPLAY = "com.apple.airplay.amazon.airplay";

    /** Called by the launcher right before it opens an app Fire OS hosts in its own launcher. */
    static void allowAmazonLauncherBriefly() {
        allowAmazonLauncherFor(GRACE_MS);
    }

    /** Leaves Amazon's launcher alone for this long; a logged Home press still comes back here. */
    static void allowAmazonLauncherFor(long ms) {
        graceUntil = SystemClock.uptimeMillis() + ms;
    }

    private static volatile HomeKeyService instance;
    /** MainActivity is resumed. Amazon reports its home again after this launcher is back; those are stale. */
    private static volatile boolean launcherInFront;

    /** Called by MainActivity from onResume and onPause. */
    static void setLauncherInFront(boolean inFront) {
        launcherInFront = inFront;
    }

    /** This launcher as it last looked (MainActivity, on leaving); the cover shows it instead of black. */
    private static volatile Bitmap coverPicture;

    static void setCoverPicture(Bitmap picture) {
        coverPicture = picture;
    }

    /** Called by MainActivity once its first frame after a resume is on screen: the cover can go. */
    static void launcherDrawn() {
        HomeKeyService s = instance;
        if (s != null) s.handler.postDelayed(s.hideCover, COVER_AFTER_DRAW_MS);
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    /**
     * Reading another app's screen waits for that app's main thread. Amazon's home is busy for up to a
     * second after Home, and this service shares its main thread with MainActivity, so reading there kept
     * this launcher from drawing (and the cover up) until Amazon answered. All reads run here instead.
     */
    private HandlerThread readerThread;
    private Handler reader;
    private final Runnable check = this::bounceIfFireHome;
    private final Runnable requestCheck = this::requestCheck;
    private final Runnable cancelCheck = this::cancelCheck;
    /** Class of Amazon's launcher activity last in front; its home tab can only be in its home activity. */
    private volatile String fireActivity;

    private static final String TAG = "HomeKeyService";
    /**
     * A picture of this launcher (black before there is one); hides Amazon's home while this launcher comes back.
     * It lives on its own thread: Home often comes while the main thread is busy (this launcher pausing, its
     * screen changing windows), and a cover added there came up after Amazon's home had drawn, a black blink.
     */
    private View cover;                                                 // cover thread
    private boolean coverDrawn;                                         // cover thread
    private final List<Runnable> whenCoverDrawn = new ArrayList<>();    // cover thread; each runs on main
    /** A cover is up or on its way; any thread. */
    private volatile boolean coverUp;
    private HandlerThread coverThread;
    private Handler coverH;
    private final Runnable coverMax = () -> {
        coverUp = false;
        hideCoverNow();
    };
    /**
     * After our first frame is out. Fire OS holds the switch to this launcher while the cover is up and then
     * fades it in from black (≈0.3 s) once the cover goes, so a later lift only makes the picture stay longer.
     */
    private static final long COVER_AFTER_DRAW_MS = 50;
    /** Fallback when MainActivity's first-frame call does not come: lift this long after its window appears. */
    private static final long COVER_LIFT_MS = 120;
    /**
     * Never leave the screen covered if this launcher does not come back (it crashed, or Fire OS refused).
     * Fire OS (RS8185) holds this launcher's start for 5 s after Home, so less would show Amazon's home.
     */
    private static final long COVER_MAX_MS = 6000;
    /**
     * MainActivity's own screen, working, in a window of this service while Fire OS holds the activity back
     * (see MainActivity.lendScreen); preferred over the picture whenever the activity is alive.
     */
    private View overlay;
    /** Hand the screen back by this time even if MainActivity never resumes, so it cannot stay up for good. */
    private static final long OVERLAY_MAX_MS = 9000;
    private final Runnable overlayWatchdog = this::hideOverlay;
    /** MainActivity is usually back within ~0.5 s of Home; later than this, Fire OS is holding it (up to 5 s). */
    private static final long OVERLAY_AFTER_MS = 700;
    private final Runnable overlayIfHeld = () -> {
        if (!launcherInFront && !showOverlay()) showCover();
    };

    /** Called by MainActivity from onResume: Fire OS let it in, so its screen goes back into its own window. */
    static void takeScreenBack() {
        HomeKeyService s = instance;
        if (s == null) return;
        s.handler.removeCallbacks(s.overlayIfHeld);
        s.overlayPending = false;   // too late for the overlay now
        if (s.overlay == null) return;
        // Removing the overlay before MainActivity's first frame shows Fire OS's black fade-in (a blink on Home
        // pressed at home). Bridge that with the picture, which launcherDrawn lifts after the first frame.
        s.underNewCover(s::hideOverlay);
    }

    /** The overlay waits for the picture's first frame, so neither new window shows black before it draws. */
    private boolean overlayPending;
    /** Amazon reports its home twice per Home press, 300-500 ms apart; one bounce covers both. */
    private static final long BOUNCE_REPEAT_MS = 1500;
    private long bounceAt;
    private final Runnable hideCover = this::hideCover;
    // Reader thread only.
    private boolean checkPending;
    private int retries;
    private static final int MAX_RETRIES = 5;

    private static final String READ_LOGS = "android.permission.READ_LOGS";
    private volatile boolean watchingLog;
    private volatile Process logcat;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        readerThread = new HandlerThread(TAG);
        readerThread.start();
        reader = new Handler(readerThread.getLooper());
        coverThread = new HandlerThread(TAG + "-cover", android.os.Process.THREAD_PRIORITY_DISPLAY);
        coverThread.start();
        coverH = new Handler(coverThread.getLooper());
        instance = this;
        // The log group comes with the process, so a grant counts once this process was started after it.
        if (checkSelfPermission(READ_LOGS) == PackageManager.PERMISSION_GRANTED) {
            watchingLog = true;
            new Thread(this::watchLog, TAG + "-log").start();
        }
    }

    @Override
    public boolean onUnbind(Intent intent) {
        instance = null;
        hideCover();
        hideOverlay();
        if (readerThread != null) readerThread.quitSafely();
        if (coverThread != null) coverThread.quitSafely();
        watchingLog = false;
        Process p = logcat;
        if (p != null) p.destroy();
        return super.onUnbind(intent);
    }

    // ---- log thread --------------------------------------------------------------------------------

    private void watchLog() {
        while (watchingLog) {
            long since = System.currentTimeMillis();
            try {
                // -T 1 starts at the newest line instead of the whole buffer. -v uid stamps each line with
                // the uid of the process that wrote it, which (unlike the text) another app cannot fake.
                logcat = new ProcessBuilder("logcat", "-b", "system", "-v", "epoch", "-v", "uid", "-T", "1",
                        "ActivityTaskManager:I", "*:S").redirectErrorStream(true).start();
                BufferedReader r = new BufferedReader(new InputStreamReader(logcat.getInputStream()));
                Log.i(TAG, "watching the log for Home");
                String line;
                while (watchingLog && (line = r.readLine()) != null) {
                    if (!isHomePress(line, since)) continue;
                    // Straight from here, not after the main thread: Amazon's home draws within ~0.2 s.
                    if (coverPicture != null) showCover();
                    handler.post(this::onHomeLogged);
                }
            } catch (IOException e) {
                Log.w(TAG, "log watch failed", e);
            } finally {
                Process p = logcat;
                if (p != null) p.destroy();
            }
            if (watchingLog) SystemClock.sleep(5000);   // logcat ended (it does on a log reset): start again
        }
    }

    /**
     * Fire OS starting Amazon's home for the remote's Home (system or root uid; a tile or app would show its
     * own uid), logged no earlier than {@code since} (wall-clock ms; -T 1 replays the newest, older line).
     * The line is "time writer-uid pid tid level tag: message"; any app can write that text with that tag,
     * so only a line written by the system itself counts.
     */
    static boolean isHomePress(String line, long since) {
        if (!line.contains("cat=[android.intent.category.HOME]") || !line.contains("cmp=" + FIRE_LAUNCHER + "/")) return false;
        String t = line.trim();
        if (!t.endsWith("from uid 1000") && !t.endsWith("from uid 0")) return false;
        String[] f = t.split("\\s+", 3);
        if (f.length < 3 || !(f[1].equals("1000") || f[1].equals("system"))) return false;
        try {
            return (long) (Double.parseDouble(f[0]) * 1000) >= since;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Main thread. Home while this launcher is in front: Fire OS is about to put its home over us, see launcherPaused. */
    private void onHomeLogged() {
        Log.i(TAG, "home logged");
        if (launcherInFront) {
            homeOnLauncherAt = SystemClock.uptimeMillis();
            // The log thread put the picture up; should Fire OS not move this launcher at all, take it down.
            handler.postDelayed(() -> {
                if (launcherInFront && overlay == null && !overlayPending) hideCover();
            }, HOME_ON_LAUNCHER_MS);
            return;
        }
        reader.post(cancelCheck);
        bounce();
    }

    /** Home logged while this launcher was in front (uptime ms); it pauses once Amazon's home comes up. */
    private long homeOnLauncherAt = -HOME_ON_LAUNCHER_MS;
    private static final long HOME_ON_LAUNCHER_MS = 1500;

    /**
     * Called by MainActivity from onPause. After a Home press on this launcher, come straight back instead of
     * waiting for Amazon's home to report itself.
     */
    static void launcherPaused() {
        HomeKeyService s = instance;
        if (s == null || SystemClock.uptimeMillis() - s.homeOnLauncherAt >= HOME_ON_LAUNCHER_MS) return;
        s.homeOnLauncherAt = -HOME_ON_LAUNCHER_MS;
        s.reader.post(s.cancelCheck);
        s.bounce();
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code != KeyEvent.KEYCODE_ALL_APPS && code != KeyEvent.KEYCODE_HOME) return false;
        // Already home: no new window would lift a cover, so don't show one.
        if (event.getAction() == KeyEvent.ACTION_DOWN && !launcherInFront) showCover();
        if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) goHome();
        return true;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        CharSequence pkg = event.getPackageName();
        if (pkg == null) return;
        boolean stateChanged = event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
        // The cover is a window of this package too, so wait for the launcher's own activity.
        if (coverUp && stateChanged && getPackageName().contentEquals(pkg)
                && MainActivity.class.getName().contentEquals(String.valueOf(event.getClassName()))) {
            handler.removeCallbacks(hideCover);
            handler.postDelayed(hideCover, COVER_LIFT_MS);
        }
        if (!FIRE_LAUNCHER.contentEquals(pkg) || reader == null) return;
        CharSequence cls = event.getClassName();
        // Popups inside Amazon's launcher report view classes; only activities say which screen is in front.
        if (stateChanged && cls != null && cls.toString().endsWith("Activity")) fireActivity = cls.toString();
        // Fast path: Amazon's home activity just came to the front (Home from an app, HDMI, Settings, boot).
        // Leave at once so it is on screen as briefly as possible. Opening the Appstore also lands here, so
        // the grace period lets that through and the tree check below takes over.
        if (stateChanged && cls != null && isHome(cls) && SystemClock.uptimeMillis() >= graceUntil) {
            reader.post(cancelCheck);
            bounce();
            return;
        }
        // A bounce is under way, we are back, or Amazon is showing Settings (no home tab there).
        if (coverUp || overlay != null || launcherInFront || !isHome(fireActivity)) return;
        reader.post(requestCheck);
    }

    /** Amazon's home activity; null (nothing seen yet, e.g. right after boot) counts as home. */
    private static boolean isHome(CharSequence cls) {
        return cls == null || cls.toString().contains("HomeActivity");
    }

    /** Covers Amazon's home and comes back here, once per Home press. Main thread. */
    private void bounce() {
        long now = SystemClock.uptimeMillis();
        if (launcherInFront) return;
        // Every time, also on a repeat: Home pressed again while coming back puts Amazon's home on top again.
        // Start first: adding the windows takes up to 0.2 s and the start does not need them.
        goHome();
        if ((coverUp || overlay != null || overlayPending) && now - bounceAt < BOUNCE_REPEAT_MS) return;
        bounceAt = now;
        // The picture is enough when Fire OS lets this launcher straight back (it usually does); every extra
        // window swap is one more chance for Fire OS's black fade-in. The working overlay only when held back.
        showCover();
        handler.removeCallbacks(overlayIfHeld);
        handler.postDelayed(overlayIfHeld, OVERLAY_AFTER_MS);
    }

    // ---- reader thread ---------------------------------------------------------------------------

    private void requestCheck() {
        // Amazon's home animates constantly (autoplaying banner), so a debounce would never fire:
        // look at most once per CHECK_DELAY_MS instead.
        if (checkPending) return;
        retries = 0;
        checkPending = true;
        reader.postDelayed(check, CHECK_DELAY_MS);
    }

    private void cancelCheck() {
        reader.removeCallbacks(check);
        checkPending = false;
    }

    private void bounceIfFireHome() {
        checkPending = false;
        if (launcherInFront) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || !FIRE_LAUNCHER.contentEquals(root.getPackageName())) {
            // Amazon's launcher sent the event but another window is still active (Home pressed in an app or
            // in Settings): look again shortly instead of waiting for its next event. Not once we are back.
            boolean ours = root != null && getPackageName().contentEquals(root.getPackageName());
            if (root != null) root.recycle();
            if (!ours && retries++ < MAX_RETRIES) {
                checkPending = true;
                reader.postDelayed(check, CHECK_DELAY_MS);
            }
            return;
        }
        retries = 0;
        try {
            // The nav tab ids are Compose test tags, which the id lookup does not find, so walk the tree.
            if (hasViewId(root, FIRE_HOME_TAB, 0) && SystemClock.uptimeMillis() >= graceUntil) {
                handler.post(this::bounce);
                return;
            }
            // Amazon's home activity is in front (the Appstore inside it, or the grace period): keep looking,
            // since switching tabs inside it may send no further events. Its Settings has no home tab.
            if (isHome(fireActivity)) {
                checkPending = true;
                reader.postDelayed(check, POLL_MS);
            }
        } finally {
            root.recycle();
        }
    }

    // ---- main thread -----------------------------------------------------------------------------

    /** Finds a view id anywhere near the top of the tree. The nav sits near the top. */
    private static boolean hasViewId(AccessibilityNodeInfo node, String id, int depth) {
        if (node == null || depth > 12) return false;
        if (id.equals(node.getViewIdResourceName())) return true;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            boolean found = hasViewId(child, id, depth + 1);
            child.recycle();
            if (found) return true;
        }
        return false;
    }

    /** Shows the picture, then runs r (main thread) once it is on screen; at once when there is no picture. */
    private void underNewCover(Runnable r) {
        if (coverPicture == null) {
            r.run();
            return;
        }
        showCover(r);
    }

    /** Runs r on v's thread once v's next frame is on screen. */
    private static void afterFirstFrame(View v, Runnable r) {
        v.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                v.getViewTreeObserver().removeOnPreDrawListener(this);
                Choreographer.getInstance().postFrameCallback(t -> r.run());
                return true;
            }
        });
    }

    private void showCover() {
        showCover(null);
    }

    /** Any thread. Shows the picture; onDrawn (may be null) then runs on the main thread once it is on screen. */
    private void showCover(Runnable onDrawn) {
        handler.removeCallbacks(hideCover);
        coverUp = true;
        coverH.post(() -> showCoverNow(onDrawn));
    }

    /** Cover thread. */
    private void showCoverNow(Runnable onDrawn) {
        if (onDrawn != null) whenCoverDrawn.add(onDrawn);
        if (!coverUp) {   // hidden again before it came up
            runWhenCoverDrawn();
            return;
        }
        coverH.removeCallbacks(coverMax);
        coverH.postDelayed(coverMax, COVER_MAX_MS);
        if (cover != null) {
            if (coverDrawn) runWhenCoverDrawn();
            return;
        }
        Log.i(TAG, "cover show");
        // Translucent: until its first draw a new window shows what is under it, where an opaque one shows black.
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.windowAnimations = 0;
        // This launcher as it looked when left, instead of black, while it comes back.
        Bitmap picture = coverPicture;
        View v;
        if (picture != null) {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.FIT_XY);
            iv.setImageBitmap(picture);
            v = iv;
        } else {
            v = new View(this);
        }
        v.setBackgroundColor(Color.BLACK);
        try {
            ((WindowManager) getSystemService(WINDOW_SERVICE)).addView(v, lp);
            cover = v;
            coverDrawn = false;
            afterFirstFrame(v, () -> {
                if (cover != v) return;
                coverDrawn = true;
                runWhenCoverDrawn();
            });
        } catch (RuntimeException e) {
            Log.w(TAG, "cover failed", e);
            runWhenCoverDrawn();
        }
    }

    /** Cover thread: whoever waits for the picture goes ahead, on the main thread. */
    private void runWhenCoverDrawn() {
        for (Runnable r : whenCoverDrawn) handler.post(r);
        whenCoverDrawn.clear();
    }

    /** Any thread. */
    private void hideCover() {
        handler.removeCallbacks(hideCover);
        coverUp = false;
        coverH.post(this::hideCoverNow);
    }

    /** Cover thread. */
    private void hideCoverNow() {
        coverH.removeCallbacks(coverMax);
        runWhenCoverDrawn();
        if (cover == null || coverUp) return;   // shown again meanwhile
        Log.i(TAG, "cover hide");
        try {
            ((WindowManager) getSystemService(WINDOW_SERVICE)).removeView(cover);
        } catch (RuntimeException ignored) {
        }
        cover = null;
        coverDrawn = false;
    }

    /**
     * Puts MainActivity's screen over Amazon's home: the picture first, then the working screen over it once
     * the picture is drawn, and the picture goes once the screen is drawn. False when there is none to borrow.
     */
    private boolean showOverlay() {
        if (overlay != null || overlayPending) return true;
        if (!MainActivity.canLendScreen()) return false;
        overlayPending = true;
        underNewCover(() -> {
            if (!overlayPending || launcherInFront) return;   // MainActivity came back first
            overlayPending = false;
            // Not once handed back: the picture then bridges to MainActivity's first frame instead.
            if (attachOverlay()) afterFirstFrame(overlay, () -> {
                if (overlay != null) hideCover();
            });
        });
        return true;
    }

    private boolean attachOverlay() {
        View screen = MainActivity.lendScreen();
        if (screen == null) return false;
        // Focusable, unlike the cover: the remote works on this screen while Fire OS holds the activity.
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.windowAnimations = 0;
        try {
            ((WindowManager) getSystemService(WINDOW_SERVICE)).addView(screen, lp);
        } catch (RuntimeException e) {
            Log.w(TAG, "overlay failed", e);
            MainActivity.screenReturned(screen);
            return false;
        }
        Log.i(TAG, "overlay show");
        overlay = screen;
        handler.removeCallbacks(overlayWatchdog);
        handler.postDelayed(overlayWatchdog, OVERLAY_MAX_MS);
        return true;
    }

    private void hideOverlay() {
        handler.removeCallbacks(overlayWatchdog);
        View screen = overlay;
        if (screen == null) return;
        overlay = null;
        Log.i(TAG, "overlay hide");
        try {
            // At once, not on the next frame: MainActivity puts the same view back into its window right after.
            ((WindowManager) getSystemService(WINDOW_SERVICE)).removeViewImmediate(screen);
        } catch (RuntimeException ignored) {
        }
        MainActivity.screenReturned(screen);
    }

    private void goHome() {
        Intent home = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .setPackage(getPackageName())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        startActivity(home);
    }

    @Override
    public void onInterrupt() {
    }
}
