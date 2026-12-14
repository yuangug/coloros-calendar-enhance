package com.lcodexs.coursealarm;

import android.app.Activity;
import android.graphics.Rect;
import android.view.*;
import java.util.function.BooleanSupplier;

/** Observes just the existing course accessory. Never replaces COUI's touch listener. */
final class MoreButtonHold implements Runnable {
    static final int HOLD_MS = 5000;
    private final Activity activity;
    private final BooleanSupplier start;
    private final Rect hit = new Rect();
    private final int slop;
    private float x, y;
    private long due;
    private View button;
    private boolean fired;

    MoreButtonHold(Activity activity, BooleanSupplier start) {
        this.activity = activity;
        this.start = start;
        slop = ViewConfiguration.get(activity).getScaledTouchSlop();
    }

    boolean handle(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancel();
            fired = false;
            View v = BarMode.moreButton(activity);
            x = ev.getRawX(); y = ev.getRawY();
            if (v != null && inside(v,x,y) && ThemeStore.style(activity) != ThemeStore.STYLE_CLASSIC) {
                button = v;
                due = ev.getDownTime()+HOLD_MS;
                v.getHandler().postAtTime(this, due);
            }
        } else if (button != null) {
            float dx = ev.getRawX()-x, dy = ev.getRawY()-y;
            if (action == MotionEvent.ACTION_CANCEL || ev.getPointerCount()!=1 ||
                    dx*dx+dy*dy > slop*slop || !inside(button,ev.getRawX(),ev.getRawY())) cancel();
            else if (action == MotionEvent.ACTION_UP) {
                if (ev.getEventTime() >= due) run();
                else cancel();
            }
        }
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) {
            boolean consume = fired;
            fired = false;
            return consume && action == MotionEvent.ACTION_UP;
        }
        return false;
    }

    private boolean inside(View v, float sx, float sy) {
        if (!v.isAttachedToWindow() || !v.isShown() || !v.isEnabled() || !v.getGlobalVisibleRect(hit)) return false;
        int[] offset = new int[2];
        v.getRootView().getLocationOnScreen(offset);
        return hit.contains((int)sx-offset[0], (int)sy-offset[1]);
    }

    void cancel() {
        if (button != null) button.removeCallbacks(this);
        button = null;
    }

    @Override public void run() {
        View v = button;
        cancel();
        if (v == null || !activity.hasWindowFocus() || v != BarMode.moreButton(activity) || !inside(v,x,y)) return;
        try {
            if (start.getAsBoolean()) {
                fired = true;
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            }
        } catch (RuntimeException | LinkageError e) {
            Logx.w(CourseAlarmEntry.TAG, "课程彩蛋未启动: " + e);
        }
    }
}
