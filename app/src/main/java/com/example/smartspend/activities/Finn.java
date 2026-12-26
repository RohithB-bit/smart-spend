package com.example.smartspend.activities;

import android.animation.ValueAnimator;
import android.os.Build;
import android.widget.ImageView;
import com.example.smartspend.R;

/** All callbacks live on the dashboard view and are removed when it leaves the screen. */
final class Finn {
    private final ImageView view;
    private int resting = R.drawable.finn_idle;
    private boolean visible;
    private boolean reacting;
    private final Runnable blink = () -> react(R.drawable.finn_blink, 155);
    private final Runnable reset = this::rest;

    Finn(ImageView view) {
        this.view = view;
    }

    void resume() {
        visible = true;
        rest();
    }

    void pause() {
        visible = false;
        cancel();
    }

    void update(boolean exhausted, boolean near) {
        int pose = exhausted ? R.drawable.finn_empty : near ? R.drawable.finn_warning : R.drawable.finn_idle;
        if (resting != pose) {
            resting = pose;
            rest();
        }
    }

    void saved() {
        react(R.drawable.finn_wallet, 1450);
    }

    boolean celebrate() {
        return react(R.drawable.finn_celebrate, 3000);
    }

    private boolean motionEnabled() {
        return Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled();
    }

    private boolean react(int pose, long duration) {
        if (!visible || !motionEnabled() || resting != R.drawable.finn_idle) return false;
        if (reacting && pose == R.drawable.finn_celebrate) return false;
        cancel();
        reacting = true;
        view.setImageResource(pose);
        view.postDelayed(reset, duration);
        return true;
    }

    private void cancel() {
        view.removeCallbacks(blink);
        view.removeCallbacks(reset);
        reacting = false;
    }

    private void rest() {
        cancel();
        view.setImageResource(resting);
        if (visible && resting == R.drawable.finn_idle && motionEnabled()) view.postDelayed(blink, 8200);
    }
}
