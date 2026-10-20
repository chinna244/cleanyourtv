package com.gathin.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;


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
 * Enable over adb:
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
        graceUntil = SystemClock.uptimeMillis() + GRACE_MS;
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable check = this::bounceIfFireHome;

    private static final String TAG = "HomeKeyService";
    /** Black like the launcher's window background; hides Amazon's home while this launcher comes back. */
    private View cover;
    /** Our first frame is drawn shortly after our window appears; lift the cover after that. */
    private static final long COVER_LIFT_MS = 120;
    /** Never leave the screen black if this launcher does not come back (it crashed, or Fire OS refused). */
    private static final long COVER_MAX_MS = 2500;
    private final Runnable hideCover = this::hideCover;
    private boolean checkPending;
    private int retries;
    private static final int MAX_RETRIES = 5;

    @Override
    public boolean onUnbind(Intent intent) {
        hideCover();
        return super.onUnbind(intent);
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code != KeyEvent.KEYCODE_ALL_APPS && code != KeyEvent.KEYCODE_HOME) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN) showCover();
        if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) goHome();
        return true;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        CharSequence pkg = event.getPackageName();
        if (pkg == null) return;
        // The cover is a window of this package too, so wait for the launcher's own activity.
        if (cover != null && event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && getPackageName().contentEquals(pkg)
                && MainActivity.class.getName().contentEquals(String.valueOf(event.getClassName()))) {
            handler.removeCallbacks(hideCover);
            handler.postDelayed(hideCover, COVER_LIFT_MS);
        }
        if (!FIRE_LAUNCHER.contentEquals(pkg)) return;
        // Fast path: Amazon's home activity just came to the front (Home from an app, HDMI, Settings, boot).
        // Leave at once so it is on screen as briefly as possible. Opening the Appstore also lands here, so
        // the grace period lets that through and the tree check below takes over.
        CharSequence cls = event.getClassName();
        if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && cls != null
                && cls.toString().contains("HomeActivity") && SystemClock.uptimeMillis() >= graceUntil) {
            handler.removeCallbacks(check);
            checkPending = false;
            showCover();
            goHome();
            return;
        }
        // Amazon's home animates constantly (autoplaying banner), so a debounce would never fire:
        // look at most once per CHECK_DELAY_MS instead.
        if (checkPending) return;
        retries = 0;
        checkPending = true;
        handler.postDelayed(check, CHECK_DELAY_MS);
    }

    private void bounceIfFireHome() {
        checkPending = false;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || !FIRE_LAUNCHER.contentEquals(root.getPackageName())) {
            // Amazon's launcher sent the event but another window is still active (Home pressed in an app or
            // in Settings): look again shortly instead of waiting for its next event.
            if (root != null) root.recycle();
            if (retries++ < MAX_RETRIES) {
                checkPending = true;
                handler.postDelayed(check, CHECK_DELAY_MS);
            }
            return;
        }
        retries = 0;
        try {
            // The nav tab ids are Compose test tags, which the id lookup does not find, so walk the tree.
            if (hasViewId(root, FIRE_HOME_TAB, 0) && SystemClock.uptimeMillis() >= graceUntil) {
                showCover();
                goHome();
                return;
            }
            // Amazon's launcher is in front (Appstore, Settings, or the grace period): keep looking, since
            // switching tabs inside it may send no further events.
            checkPending = true;
            handler.postDelayed(check, POLL_MS);
        } finally {
            root.recycle();
        }
    }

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

    private void showCover() {
        handler.removeCallbacks(hideCover);
        handler.postDelayed(hideCover, COVER_MAX_MS);
        Log.d(TAG, "cover show (already=" + (cover != null) + ")");
        if (cover != null) return;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.OPAQUE);
        lp.windowAnimations = 0;
        View v = new View(this);
        v.setBackgroundColor(Color.BLACK);
        try {
            ((WindowManager) getSystemService(WINDOW_SERVICE)).addView(v, lp);
            cover = v;
        } catch (RuntimeException e) {
            Log.w(TAG, "cover failed", e);
        }
    }

    private void hideCover() {
        handler.removeCallbacks(hideCover);
        if (cover == null) return;
        Log.d(TAG, "cover hide");
        try {
            ((WindowManager) getSystemService(WINDOW_SERVICE)).removeView(cover);
        } catch (RuntimeException ignored) {
        }
        cover = null;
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
