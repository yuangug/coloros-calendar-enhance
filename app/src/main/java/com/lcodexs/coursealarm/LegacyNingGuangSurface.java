package com.lcodexs.coursealarm;

import android.graphics.Canvas;
import android.graphics.Matrix;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

/** COUI-Kit material fallback for small in-window controls on pre-material ColorOS builds. */
@android.annotation.TargetApi(33)
final class LegacyNingGuangSurface implements View.OnAttachStateChangeListener,
        ViewTreeObserver.OnPreDrawListener {
    private final View target;
    private final float requestedRadius;
    private final Runnable fallback;
    private final Matrix previous = new Matrix();
    private ViewGroup source;
    private GlassScene scene;
    private CouiKitCourseMaterial material;
    private CouiKitCourseMaterial.Surface surface;
    private int width, height, configuration = -1;
    private int generation = -1;
    private boolean released;

    LegacyNingGuangSurface(View target, float radius, Runnable fallback) {
        this.target = target;
        this.requestedRadius = radius;
        this.fallback = fallback;
        target.addOnAttachStateChangeListener(this);
        if (target.isAttachedToWindow()) observe();
    }

    @Override public void onViewAttachedToWindow(View view) { observe(); }

    private void observe() {
        if (released) return;
        ViewTreeObserver observer = target.getViewTreeObserver();
        if (observer.isAlive()) observer.addOnPreDrawListener(this);
    }

    @Override public void onViewDetachedFromWindow(View view) { releaseResources(); }

    @Override public boolean onPreDraw() {
        if (released || !target.isAttachedToWindow() || target.getWidth() <= 0
                || target.getHeight() <= 0 || !target.isShown() || target.getWindowVisibility() != View.VISIBLE) return true;
        try {
            if (scene == null) {
                if (!(target.getRootView() instanceof ViewGroup root) || !target.isHardwareAccelerated()) {
                    fail(null);
                    return true;
                }
                source = root;
                scene = new GlassScene(source, true);
                material = new CouiKitCourseMaterial();
                surface = material.new Surface();
            }
            scene.capture(target.getDrawingTime());
            material.prepare(scene, NingGuang.night(target.getContext()));
            int nextConfiguration = target.getResources().getConfiguration().hashCode();
            boolean resized = width != target.getWidth() || height != target.getHeight() || configuration != nextConfiguration;
            if (resized) {
                width = target.getWidth();
                height = target.getHeight();
                float radius = requestedRadius > 0 ? requestedRadius : height / 2f;
                configuration = nextConfiguration;
                float density = target.getResources().getDisplayMetrics().density;
                if (Math.min(width, height) < 160f * density)
                    surface.resizeCompact(width, height, radius, radius, density);
                else surface.resize(width, height, radius, radius, density);
            }
            Matrix transform = CourseDetailMaterial.betweenWindows(target, source);
            if (resized || generation != scene.generation || !transform.equals(previous)) {
                surface.map(transform);
                generation = scene.generation;
                previous.set(transform);
                target.invalidate();
            }
            if (scene.animated()) target.postInvalidateOnAnimation();
        } catch (RuntimeException | LinkageError | OutOfMemoryError error) {
            fail(error);
        }
        return true;
    }

    void draw(Canvas canvas) {
        if (released || surface == null || !canvas.isHardwareAccelerated()) return;
        try { surface.draw(canvas, target.getWidth(), target.getHeight()); }
        catch (RuntimeException | LinkageError | OutOfMemoryError error) { fail(error); }
    }

    private void fail(Throwable error) {
        Logx.w(CourseAlarmEntry.TAG, "ColorOS 16 小型凝光材质暂不可用: " + (error == null ? "无硬件绘制窗口" : error));
        release();
        if (fallback != null) target.post(() -> { if (target.isAttachedToWindow()) fallback.run(); });
    }

    void release() {
        if (released) return;
        released = true;
        target.removeOnAttachStateChangeListener(this);
        releaseResources();
    }

    private void releaseResources() {
        ViewTreeObserver observer = target.getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnPreDrawListener(this);
        if (material != null) material.release();
        if (scene != null) scene.release();
        surface = null;
        material = null;
        scene = null;
        source = null;
        width = height = 0;
        generation = -1;
    }
}
