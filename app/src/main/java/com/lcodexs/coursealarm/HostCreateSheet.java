package com.lcodexs.coursealarm;

import android.app.Activity;
import android.app.Dialog;
import android.view.View;

import java.lang.reflect.Method;

/**
 * 「创建课表」—— **调用宿主原生的那个底部面板**，不自己画。
 *
 * 宿主 SchoolTimeTableActivity 里点「创建课表」走的是
 *   ImportCourseTableHelper.G/N(FragmentActivity, boolean)
 *   → COUIBottomSheetDialog + R.layout.dialog_create_course
 *   → 三个入口：拍照导入（coloros.intent.action.EXCEL_SCANNER）/ 相册导入 / 手动创建
 *
 * 模块以前直接 startActivity(CreateCourseTableActivity) —— 那只是「手动创建」那一支，
 * 拍照 / 相册两条入口就这样被吃掉了。这里改回复用宿主方法，样式与原生逐像素一致
 * （同一个 dialog 类、同一个 style、同一份 layout 和图标资源）。
 */
final class HostCreateSheet {
    private static final String T = CourseAlarmEntry.TAG;

    private HostCreateSheet() {
    }

    /**
     * @return true = 已弹出宿主面板；false = 宿主这一版没有该方法，调用方自行兜底
     */
    static boolean show(Activity a) {
        if (a == null) return false;
        ClassLoader host = a.getClassLoader();
        try {
            Method target = HostCompat.createSheet(host);
            if (!target.getParameterTypes()[0].isInstance(a)) return false;
            // isCanCancel=false is the host's first-use setup mode: both cancelling
            // the dialog and pressing its close button save a default timetable.
            // The enhanced menu is an explicit create action, so dismissal must be inert.
            target.invoke(null, a, Boolean.TRUE);
            try {
                int titleId = a.getResources().getIdentifier("tv_title", "id", a.getPackageName());
                int takeId = a.getResources().getIdentifier("ll_take", "id", a.getPackageName());
                for (java.lang.reflect.Field field : target.getDeclaringClass().getDeclaredFields()) {
                    if (!java.lang.reflect.Modifier.isStatic(field.getModifiers())
                            || !Dialog.class.isAssignableFrom(field.getType())) continue;
                    field.setAccessible(true);
                    Object value = field.get(null);
                    if (value instanceof Dialog dialog && dialog.isShowing()) {
                        View title = dialog.findViewById(titleId);
                        if (title != null && title.getParent() instanceof View root && root.findViewById(takeId) != null) {
                            CouiPanelCompat.installFallback(a, dialog, root);
                            break;
                        }
                    }
                }
            } catch (Exception | LinkageError error) {
                Logx.w(T, "保留创建课表原生背景: " + error);
            }
            Logx.i(T, "创建课表：已弹宿主原生面板 method=" + target.getName()
                    + "（拍照导入 / 相册导入 / 手动创建）");
            return true;
        } catch (Throwable t) {
            Logx.e(T, "创建课表：弹宿主面板失败", t);
            return false;
        }
    }
}
