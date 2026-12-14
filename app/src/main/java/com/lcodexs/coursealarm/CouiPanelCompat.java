package com.lcodexs.coursealarm;

import android.app.Activity;
import android.app.Dialog;
import android.os.Build;
import android.view.View;

import java.lang.reflect.Method;

/** Keep optional COUI decoration out of the dialog's content and result lifecycle. */
final class CouiPanelCompat {
    private CouiPanelCompat() {}

    static void setContent(Activity owner, Dialog dialog, View content) {
        // COUI checks the blur builder while inflating the frame. The alternative
        // setPanelBackground(Drawable) is a no-op until that frame exists.
        boolean nativeBlur = enableNative(dialog);
        dialog.setContentView(content);
        if (!nativeBlur && Build.VERSION.SDK_INT >= 33) install(owner, dialog, null);
    }

    static void installFallback(Activity owner, Dialog dialog, View hostContent) {
        if (dialog == null || Build.VERSION.SDK_INT < 33 || nativeVersion(dialog.getClass().getClassLoader())) return;
        install(owner, dialog, hostContent);
    }

    private static void install(Activity owner, Dialog dialog, View hostContent) {
        try {
            CouiKitPanel.install(owner, dialog, hostContent);
        } catch (Exception | LinkageError | OutOfMemoryError failure) {
            Logx.w(CourseAlarmEntry.TAG, "COUI-Kit 面板不可用，保留宿主背景: " + failure);
        }
    }

    static void installPopupFallback(Activity owner, View popupSurface) {
        if (popupSurface == null || Build.VERSION.SDK_INT < 33 || nativeVersion(owner.getClassLoader())) return;
        try {
            CouiKitPanel.installPopup(owner, popupSurface);
        } catch (Exception | LinkageError | OutOfMemoryError failure) {
            Logx.w(CourseAlarmEntry.TAG, "COUI-Kit 菜单材质不可用，保留宿主背景: " + failure);
        }
    }

    private static boolean enableNative(Dialog dialog) {
        Class<?> type = dialog.getClass();
        Method pair = Ref.methodOf(type, "setBackgroundBlur", boolean.class, boolean.class);
        Method single = Ref.methodOf(type, "setBackgroundBlur", boolean.class);
        if (pair == null && single == null) return false;
        if (!nativeVersion(type.getClassLoader())) return false;
        // Both setters return void. After a successful call, let COUI own the
        // user's blur setting, animation level and subsequent theme changes.
        if (pair != null && invoke(dialog, pair, true, false)) return true;
        return single != null && invoke(dialog, single, true);
    }

    static boolean nativeVersion(ClassLoader loader) {
        try {
            // Calendar 17 contains both setters even on ColorOS 16, but they
            // return immediately there. Check the framework, not the APK version.
            Class<?> version = Ref.cls(loader, "com.coui.appcompat.version.COUIVersionUtil");
            Method code = Ref.methodOf(version, "getOSVersionCode");
            if (code != null && ((Number) code.invoke(null)).intValue() < 40) return false;
            Class<?> effect = Ref.cls(loader, "com.coui.appcompat.COUIMaterialEffect");
            Method supported = Ref.methodOf(effect, "isMaterialVersion");
            return supported != null && Boolean.TRUE.equals(supported.invoke(null));
        } catch (Exception | LinkageError failure) {
            Logx.w(CourseAlarmEntry.TAG, "COUI 面板版本检查失败: " + failure);
            return false;
        }
    }

    private static boolean invoke(Object target, Method method, Object... args) {
        try {
            method.invoke(target, args);
            return true;
        } catch (Exception | LinkageError failure) {
            Logx.w(CourseAlarmEntry.TAG, "COUI 面板模糊调用失败: " + failure);
            return false;
        }
    }
}
