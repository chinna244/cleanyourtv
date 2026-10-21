package com.gathin.tvhome;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.media.tv.TvContract;
import android.media.tv.TvInputManager;
import android.media.tv.TvView;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Full-screen player for a passthrough input (HDMI, AV). Fire OS keeps its own HDMI player behind an
 * Amazon-signature permission (com.amazon.tv.permission.TUNE_INPUT), so the Inputs menu plays the input
 * here through the public TvView API instead. Back returns to the launcher.
 */
public class HdmiActivity extends Activity {

    static final String EXTRA_INPUT_ID = "input_id";

    private TvView tv;
    /** Shown while the input has no picture (source off or unplugged), instead of a plain black screen. */
    private TextView noSignal;

    /** Fire OS's Inputs screen, inside Amazon's home; its own player can use inputs this one cannot. */
    private static final String AMAZON_INPUTS = "com.amazon.tv.action.NAVIGATE_TO_INPUTS";
    /** Neither a picture nor a "no signal" answer by then: hand the input to Amazon's Inputs screen. */
    private static final long SETTLE_MS = 6000;
    /** How long HomeKeyService leaves Amazon's Inputs screen alone (the remote's Home still comes back). */
    private static final long AMAZON_INPUTS_MS = 30000;
    /** "No signal" this long: back to the launcher, as Fire OS's own player goes back to Amazon's home. */
    private static final long NO_SIGNAL_MS = 5000;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable notSettled = this::openAmazonInputs;
    private final Runnable noSignalHome = this::finish;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        tv = new TvView(this);
        root.addView(tv, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        noSignal = new TextView(this);
        noSignal.setText(R.string.hdmi_no_signal);
        noSignal.setTextColor(0xB3FFFFFF);
        noSignal.setTextSize(28);
        noSignal.setVisibility(View.GONE);
        root.addView(noSignal, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        setContentView(root);
        tv.setCallback(new TvView.TvInputCallback() {
            @Override
            public void onConnectionFailed(String inputId) {
                openAmazonInputs();
            }

            @Override
            public void onDisconnected(String inputId) {
                finish();
            }

            @Override
            public void onVideoAvailable(String inputId) {
                handler.removeCallbacks(notSettled);
                handler.removeCallbacks(noSignalHome);
                noSignal.setVisibility(View.GONE);
            }

            @Override
            public void onVideoUnavailable(String inputId, int reason) {
                // Tuning and buffering also report this for a moment; only a missing source is "no signal".
                boolean noSource = reason == TvInputManager.VIDEO_UNAVAILABLE_REASON_UNKNOWN
                        || reason == TvInputManager.VIDEO_UNAVAILABLE_REASON_WEAK_SIGNAL;
                handler.removeCallbacks(noSignalHome);
                if (noSource) {
                    handler.removeCallbacks(notSettled);   // an answer: nothing is plugged in
                    handler.postDelayed(noSignalHome, NO_SIGNAL_MS);
                }
                noSignal.setVisibility(noSource ? View.VISIBLE : View.GONE);
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        String id = getIntent().getStringExtra(EXTRA_INPUT_ID);
        if (id == null) {
            finish();
            return;
        }
        tv.tune(id, TvContract.buildChannelUriForPassthroughInput(id));
        handler.postDelayed(notSettled, SETTLE_MS);
    }

    /** This player cannot use the input: open Fire OS's own Inputs screen, or say so if it is missing. */
    private void openAmazonInputs() {
        handler.removeCallbacks(notSettled);
        HomeKeyService.allowAmazonLauncherFor(AMAZON_INPUTS_MS);
        try {
            startActivity(new Intent(AMAZON_INPUTS).setPackage("com.amazon.tv.launcher")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            HomeKeyService.allowAmazonLauncherFor(0);
            Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
        }
        finish();
    }

    /**
     * Release the input as soon as we start leaving, not in onStop: Fire OS's home has its own live
     * preview that waits for the HDMI hardware, and holding it until onStop made Home take ~9 s.
     * Reopening tunes again.
     */
    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(notSettled);
        handler.removeCallbacks(noSignalHome);
        tv.reset();
        finish();
    }
}
