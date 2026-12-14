package com.lcodexs.coursealarm;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.view.*;

import java.lang.reflect.Method;

/** Attaches COUI-Kit's dialog background to the host's real, clipped panel. */
@android.annotation.TargetApi(33)
final class CouiKitPanel extends Drawable implements View.OnAttachStateChangeListener,
        ViewTreeObserver.OnPreDrawListener {
    private final Dialog dialog;
    private final Window ownerWindow;
    private final View source, frame;
    private final Method setter;
    private final Matrix previous = new Matrix();
    private CouiKitBlur blur;
    private Drawable original;
    private View hostContent;
    private final java.util.Map<View, Drawable> cleared = new java.util.IdentityHashMap<>();
    private final Path popupClip = new Path();
    private Bitmap backdrop;
    private int width, height, sourceWidth, sourceHeight, configuration;
    private boolean loading, released, dark;

    static void install(Activity owner, Dialog dialog, View hostContent) throws Exception {
        View source = owner.getWindow().getDecorView();
        if (!source.isAttachedToWindow() || !source.isHardwareAccelerated()) return;
        int id = owner.getResources().getIdentifier("design_bottom_sheet", "id", owner.getPackageName());
        View frame = id == 0 ? null : dialog.findViewById(id);
        Method setter = Ref.methodOf(dialog.getClass(), "setPanelBackground", Drawable.class);
        if (frame == null || frame.getBackground() == null || setter == null
                || source.getRootView() == frame.getRootView() || frame.getBackground() instanceof CouiKitPanel) return;
        CouiKitPanel layer = new CouiKitPanel(dialog, owner.getWindow(), frame, setter);
        layer.hostContent = hostContent;
        layer.attach();
    }

    static void installPopup(Activity owner, View frame) throws Exception {
        View source = owner.getWindow().getDecorView();
        if (!source.isAttachedToWindow() || !source.isHardwareAccelerated()
                || frame.getBackground() == null || frame.getBackground() instanceof CouiKitPanel
                || frame.getRootView() == source.getRootView()) return;
        new CouiKitPanel(null, owner.getWindow(), frame, null).attach();
    }

    private void attach() {
        frame.addOnAttachStateChangeListener(this);
        if (frame.isAttachedToWindow()) onViewAttachedToWindow(frame);
    }

    private CouiKitPanel(Dialog dialog, Window ownerWindow, View frame, Method setter) {
        this.dialog = dialog;
        this.ownerWindow = ownerWindow;
        source = ownerWindow.getDecorView();
        this.frame = frame;
        this.setter = setter;
        this.original = frame.getBackground();
    }

    @Override public void onViewAttachedToWindow(View view) {
        view.getViewTreeObserver().addOnPreDrawListener(this);
    }

    @Override public void onViewDetachedFromWindow(View view) {
        release();
    }

    // Copy only the underlying Activity's surface, never the dialog or IME.
    // Keep the host's drawable visible until the first complete frame is ready.
    private void capture() {
        loading = true;
        sourceWidth = source.getWidth();
        sourceHeight = source.getHeight();
        configuration = source.getResources().getConfiguration().hashCode();
        dark = NingGuang.night(source.getContext());
        float scale = Math.min(.5f, 1440f / Math.max(sourceWidth, sourceHeight));
        Bitmap image = Bitmap.createBitmap(Math.max(1, Math.round(sourceWidth * scale)),
                Math.max(1, Math.round(sourceHeight * scale)), Bitmap.Config.ARGB_8888);
        PixelCopy.request(ownerWindow, image, result -> {
            if (released) return;
            loading = false;
            if (result != PixelCopy.SUCCESS) {
                Logx.w(CourseAlarmEntry.TAG, "COUI-Kit 窗口背景不可用: " + result);
                release();
                return;
            }
            backdrop = image;
            width = 0;
            frame.invalidate();
        }, new Handler(Looper.getMainLooper()));
    }

    @Override public boolean onPreDraw() {
        if (released || loading) return true;
        try {
            if (!source.isAttachedToWindow() || !frame.isHardwareAccelerated()) {
                release();
                return true;
            }
            if (frame.getWidth() <= 0 || frame.getHeight() <= 0
                    || source.getWidth() <= 0 || source.getHeight() <= 0) return true;
            if (backdrop == null || sourceWidth != source.getWidth() || sourceHeight != source.getHeight()
                    || configuration != source.getResources().getConfiguration().hashCode()) {
                capture();
                return true;
            }
            if (blur == null) blur = new CouiKitBlur();
            Matrix transform = CourseDetailMaterial.betweenWindows(frame, source);
            boolean resized = width != frame.getWidth() || height != frame.getHeight();
            if (resized || !transform.equals(previous) || !blur.ready()) {
                width = frame.getWidth();
                height = frame.getHeight();
                blur.record(backdrop, sourceWidth, sourceHeight, transform, width, height, dark);
                if (resized) {
                    float density = frame.getResources().getDisplayMetrics().density;
                    Object radius = Ref.field(frame, "mRadius");
                    Object offset = dialog == null ? null : Ref.call(frame, Ref.methodOf(frame.getClass(), "updateBottomCornerRadius"));
                    float corner = radius instanceof Number n ? n.floatValue() : 0;
                    if (dialog == null) {
                        Object round = Ref.field(frame, "mRoundCornerRadius");
                        if (round instanceof Number n && n.floatValue() > 0) corner = n.floatValue();
                        Object card = Ref.call(frame, Ref.methodOf(frame.getClass(), "getRadius"));
                        if (card instanceof Number n && n.floatValue() > 0) corner = n.floatValue();
                        if (corner <= 0) corner = 16 * density;
                        popupClip.reset();
                        popupClip.addRoundRect(0, 0, width, height, corner, corner, Path.Direction.CW);
                    }
                    blur.setContour(width, height, corner > 0 ? corner : 28 * density,
                            !(offset instanceof Number n) || n.intValue() == 0, density, dark);
                }
                previous.set(transform);
                invalidateSelf();
            }
            if (frame.getBackground() != this) {
                if (frame.getBackground() != null) original = frame.getBackground();
                setBackground(this);
                if (frame.getBackground() != this) release();
                else if (hostContent != null) {
                    // These two host layouts paint white on both the binding root and its container.
                    for (View child = hostContent; child != frame && child != null;
                         child = child.getParent() instanceof View parent ? parent : null) {
                        if (child.getBackground() instanceof android.graphics.drawable.ColorDrawable color) {
                            cleared.put(child, color);
                            child.setBackground(null);
                        }
                    }
                }
            }
        } catch (Exception | LinkageError | OutOfMemoryError failure) {
            Logx.w(CourseAlarmEntry.TAG, "COUI-Kit 面板回退至宿主背景: " + failure);
            release();
        }
        return true;
    }

    @Override public void draw(Canvas canvas) {
        if (!released && canvas.isHardwareAccelerated() && blur != null && blur.ready()) {
            int save = canvas.save();
            try {
                if (dialog == null) canvas.clipPath(popupClip);
                blur.draw(canvas, width, height);
                return;
            } catch (RuntimeException | LinkageError failure) {
                Logx.w(CourseAlarmEntry.TAG, "COUI-Kit 面板绘制失败: " + failure);
                frame.post(this::release);
            } finally { canvas.restoreToCount(save); }
        }
        original.setBounds(getBounds());
        original.draw(canvas);
    }

    private void release() {
        if (released) return;
        released = true;
        frame.removeOnAttachStateChangeListener(this);
        ViewTreeObserver observer = frame.getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnPreDrawListener(this);
        cleared.forEach((view, drawable) -> { if (view.getBackground() == null) view.setBackground(drawable); });
        cleared.clear();
        if (frame.getBackground() == this) {
            try { setBackground(original); }
            catch (Exception | LinkageError failure) {
                Logx.w(CourseAlarmEntry.TAG, "COUI-Kit 面板还原失败: " + failure);
            }
        }
        backdrop = null;
        if (blur != null) {
            blur.release();
            blur = null;
        }
    }

    @Override public void getOutline(Outline outline) {
        original.setBounds(getBounds());
        original.getOutline(outline);
    }

    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    @Override public void setAlpha(int alpha) { }
    @Override public void setColorFilter(ColorFilter filter) { }

    private void setBackground(Drawable background) throws Exception {
        int l = frame.getPaddingLeft(), t = frame.getPaddingTop();
        int r = frame.getPaddingRight(), b = frame.getPaddingBottom();
        if (setter != null) setter.invoke(dialog, background);
        else frame.setBackground(background);
        if (frame.getPaddingLeft() != l || frame.getPaddingTop() != t
                || frame.getPaddingRight() != r || frame.getPaddingBottom() != b)
            frame.setPadding(l, t, r, b);
    }
}
