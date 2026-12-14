package com.lcodexs.coursealarm;

import android.app.Activity;
import android.graphics.Canvas;
import android.content.Context;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.lang.ref.WeakReference;

/**
 * 底栏左右两个圆钮的「按页面独立」逻辑。
 *
 *   日历 / 待办页：保持宿主原样 —— 左＝视图菜单，右＝新建（本类 active=false 时完全不介入）
 *   课程表页    ：左＝课表页的周次选择（原顶栏第 1 个按钮的位置），右＝课表页的 ⋮ 菜单
 *
 * 不改宿主 listener：点击在 {@code View#performClick} 处拦（见 Hooks/MainTabHook），
 * 所以离开课表页时只要 active=false，宿主原有的点击行为原样生效。
 */
final class BarMode {
    private static final String T = CourseAlarmEntry.TAG;

    /** 是否处在课程表页（决定点击归属） */
    static volatile boolean active = false;

    private static LegacyIcon leftIcon, rightIcon;
    private static WeakReference<Activity> owner = new WeakReference<>(null);
    private static ButtonMaterial leftMaterial;
    private static ButtonMaterial rightMaterial;

    private BarMode() {
    }

    static void enter(Activity a) {
        if (active && owner.get() == a) {
            syncAccessories(a);
            syncButtonMaterials(a);
            setWindowBackdrop(a, true);
            selectSegment(a, 2);
            return;
        }
        Activity previous = owner.get();
        if (active && previous != null && previous != a) exit(previous);
        owner = new WeakReference<>(a);
        active = true;
        if (MainTabHook.newBar) {
            enterNew(a);
            return;
        }
        syncAccessories(a);
        setBarBackdrop(a, true);
        syncButtonMaterials(a);
        setWindowBackdrop(a, true);
        selectSegment(a, 2);
    }

    static void exit(Activity a) {
        if (!active || owner.get() != a) return;
        active = false;
        owner.clear();
        clearButtonMaterials();
        if (MainTabHook.newBar) {
            exitNew(a);
            return;
        }
        if (leftIcon!=null) leftIcon.restore();
        if (rightIcon!=null) rightIcon.restore();
        leftIcon=rightIcon=null;
        setBarBackdrop(a, false);
        setWindowBackdrop(a, false);
    }

    // ── 17.x 新底栏（COUIBottomFloatingAccessoryNavigationBar） ───────────────

    private static android.graphics.drawable.Drawable savedStartIcon, savedEndIcon;
    private static Drawable tableStartIcon, tableEndIcon;

    /** Native Fragment initialization can overwrite the icons after onResume. */
    static void syncAccessories(Activity activity) {
        if (!active || owner.get()!=activity) return;
        View backdrop=barBackdrop.get();
        if (backdrop==null || !backdrop.isAttachedToWindow()) setBarBackdrop(activity,true);
        else if (backdrop.getVisibility()==View.VISIBLE) backdrop.setVisibility(View.INVISIBLE);
        if (!MainTabHook.newBar) {
            // Calendar's fragment can reset both icons after our first frame, including
            // a late '+' on the right. Never take over the wrapper's press animation.
            boolean rebind=leftIcon==null || rightIcon==null ||
                    !leftIcon.attached() || !rightIcon.attached();
            if (rebind) {
                leftIcon=LegacyIcon.bind(activity,"float_view_menu_button","menu_mouth_handoff_default_icon_v2",
                        "选择周次",leftIcon);
                rightIcon=LegacyIcon.bind(activity,"float_add_button","table_action_more","更多",rightIcon);
                syncButtonMaterials(activity);
            }
            if (leftIcon!=null) leftIcon.sync();
            if (rightIcon!=null) rightIcon.sync();
            return;
        }
        Object bar = NewBar.barOf(activity);
        if (bar == null) return;
        Drawable start = NewBar.accessoryIcon(bar, true), end = NewBar.accessoryIcon(bar, false);
        if (tableStartIcon == null || start != tableStartIcon) {
            savedStartIcon = NewBar.swapAccessory(bar, true, activity, "ic_for_week_24");
            tableStartIcon = NewBar.accessoryIcon(bar, true);
        }
        if (tableEndIcon == null || end != tableEndIcon) {
            savedEndIcon = NewBar.swapAccessory(bar, false, activity, "table_action_more");
            tableEndIcon = NewBar.accessoryIcon(bar, false);
        }
    }

    /**
     * 新底栏没有 float_view_menu_button / float_add_button，取而代之的是左右两个「附件」圆钮：
     *   左（start accessory）= 视图切换，右（end accessory）= 新建日程
     * 课表页把它们换成 周次选择 / 课表 ⋮，点击由 {@link NewBar} 包的 listener 接管
     * （BarMode.active 为 true 时才改道，日历/待办页一点不受影响）。
     */
    private static void enterNew(Activity a) {
        Object bar = NewBar.barOf(a);
        if (bar == null) {
            Logx.w(T, "新底栏控件不存在，课表页按钮不改");
            return;
        }
        savedStartIcon = NewBar.swapAccessory(bar, true, a, "ic_for_week_24");
        savedEndIcon = NewBar.swapAccessory(bar, false, a, "table_action_more");
        tableStartIcon = NewBar.accessoryIcon(bar, true);
        tableEndIcon = NewBar.accessoryIcon(bar, false);
        setBarBackdrop(a, true);
        setWindowBackdrop(a, true);
        selectSegment(a, 2);
    }

    private static void exitNew(Activity a) {
        Object bar = NewBar.barOf(a);
        if (bar != null) {
            NewBar.restoreAccessory(bar, true, savedStartIcon);
            NewBar.restoreAccessory(bar, false, savedEndIcon);
            savedStartIcon = null;
            savedEndIcon = null;
            tableStartIcon = null;
            tableEndIcon = null;
        }
        setBarBackdrop(a, false);
        setWindowBackdrop(a, false);
    }

    /** 主题在课表页里被改过：把顶部留白条同步刷一遍（底栏底衬是恒透明的，不用重刷） */
    static void refreshBackdrop(Activity a) {
        if (!active || a == null) return;
        syncButtonMaterials(a);
        setWindowBackdrop(a, true);
    }

    private static void syncButtonMaterials(Activity activity) {
        boolean useLegacyMaterial = !MainTabHook.newBar
                && ThemeStore.style(activity) == ThemeStore.STYLE_NINGGUANG
                && Build.VERSION.SDK_INT >= 33
                && !NativeCardMaterial.supported(activity.getClassLoader());
        if (!useLegacyMaterial) {
            clearButtonMaterials();
            return;
        }
        leftMaterial = ButtonMaterial.sync(activity, leftMaterial, "float_view_menu_button");
        rightMaterial = ButtonMaterial.sync(activity, rightMaterial, "float_add_button");
    }

    private static void clearButtonMaterials() {
        ButtonMaterial left = leftMaterial, right = rightMaterial;
        leftMaterial = rightMaterial = null;
        if (left != null) left.release();
        if (right != null && right != left) right.release();
    }

    private static void materialFailed(ButtonMaterial material) {
        if (leftMaterial == material) leftMaterial = null;
        if (rightMaterial == material) rightMaterial = null;
        material.release();
    }

    // ── 顶部留白条 ──────────────────────────────────────────────────────────

    /**
     * appbar 收起后，ll_main 顶部那条（含状态栏下面）露出的是窗口的 base_background_color，
     * 主题是深色或图片时就是一道白边。这里把主题铺成 Drawable 套到 ll_main 上，离开时清掉
     * （宿主自己没给 ll_main 设背景，所以 setBackground(null) 就是原样）。
     */
    private static void setWindowBackdrop(Activity a, boolean on) {
        View main = a.findViewById(id(a, "ll_main"));
        if (main == null) {
            Logx.w(T, "ll_main 不存在");
            return;
        }
        if (on) {
            android.graphics.drawable.Drawable d = ThemeBg.windowDrawable(main);
            if (d == null) {
                main.setBackground(null);
                Logx.i(T, "顶部留白条：没有主题，保持原样");
                return;
            }
            main.setBackground(d);
            Logx.i(T, "顶部留白条 → 主题背景");
        } else {
            main.setBackground(null);
            Logx.i(T, "顶部留白条已还原");
        }
    }

    // ── 底栏底衬 ────────────────────────────────────────────────────────────

    private static WeakReference<View> barBackdrop = new WeakReference<>(null);
    private static int barVisibility;
    private static long retryBackdropAt;

    /**
     * MainCalendarFragment 在初始化末尾还会把底衬改为 botton_no_blur_bg 白色渐变。
     * 只隐藏这一层，保留宿主对 Drawable 的后续更新和按钮各自的材质。
     */
    private static void setBarBackdrop(Activity a, boolean transparent) {
        if (!transparent) {
            View original = barBackdrop.get();
            if (original != null && original.getVisibility()==View.INVISIBLE)
                original.setVisibility(barVisibility);
            barBackdrop.clear();
            retryBackdropAt=0;
            return;
        }
        if (android.os.SystemClock.uptimeMillis()<retryBackdropAt) return;
        View v = a.findViewById(id(a, "bottom_blur_view"));
        if (v == null) {
            retryBackdropAt=android.os.SystemClock.uptimeMillis()+500;
            return;
        }
        if (barBackdrop.get() == v) return;
        barBackdrop = new WeakReference<>(v);
        barVisibility=v.getVisibility();
        if (barVisibility==View.VISIBLE) v.setVisibility(View.INVISIBLE);
    }

    /**
     * performClick 处调用：返回 true 表示「这个点击归课表页」，宿主 listener 不再执行。
     */
    static boolean handleClick(View v) {
        if (!active || v == null) return false;
        Context c = v.getContext();
        if (c == null) return false;
        int left = id(c, "float_view_menu_button");
        int right = id(c, "float_add_button");
        if (left != 0 && v.getId() == left) {
            Logx.i(T, "bottom left → 课表周次选择");
            HostTablePage.showWeekPicker(v);
            return true;
        }
        if (right != 0 && v.getId() == right) {
            Logx.i(T, "bottom right → 课表 ⋮ 菜单");
            HostTablePage.showMenu(v);
            return true;
        }
        return false;
    }

    // ── 图标 ───────────────────────────────────────────────────────────────

    static View moreButton(Activity a) {
        if (!active || owner.get() != a) return null;
        if (!MainTabHook.newBar) return a.findViewById(id(a, "float_add_button"));
        Object bar = NewBar.barOf(a);
        return bar != null && Ref.callName(bar, "getEndAccessoryView") instanceof View v ? v : null;
    }

    private static final class LegacyIcon {
        final View wrapper;
        final ImageView icon;
        final Drawable course;
        final String label;
        final CharSequence originalLabel;
        Drawable original;

        static LegacyIcon bind(Activity a,String name,String drawable,String label,LegacyIcon prior) {
            View wrapper=a.findViewById(id(a,name));
            if(prior!=null && prior.wrapper==wrapper && prior.attached()) return prior;
            if(prior!=null) prior.restore();
            if(wrapper==null) return null;
            View image=wrapper.findViewById(id(a,"img_button"));
            if(image==null && Ref.callAny(wrapper,"getIconView") instanceof ImageView iv) image=iv;
            int resource=a.getResources().getIdentifier(drawable,"drawable",a.getPackageName());
            if(!(image instanceof ImageView iv) || resource==0) return null;
            return new LegacyIcon(wrapper,iv,a.getDrawable(resource).mutate(),label);
        }
        LegacyIcon(View wrapper,ImageView icon,Drawable course,String label) {
            this.wrapper=wrapper; this.icon=icon; this.course=course; this.label=label;
            originalLabel=wrapper.getContentDescription();
            original=icon.getDrawable();
        }
        boolean attached() { return icon.isAttachedToWindow() && wrapper.isAttachedToWindow(); }
        void sync() {
            if(icon.getDrawable()!=course) {
                if(icon.getDrawable()!=null) original=icon.getDrawable();
                icon.setImageDrawable(course);
            }
            if(!label.contentEquals(String.valueOf(wrapper.getContentDescription()))) wrapper.setContentDescription(label);
        }
        void restore() {
            if(icon.getDrawable()==course) icon.setImageDrawable(original);
            wrapper.setContentDescription(originalLabel);
        }
    }

    // ── 分段按钮 ───────────────────────────────────────────────────────────

    /** 让胶囊的高亮落在指定分段上（2 = 课程表）；宿主回调会再进 changeType/s，由 MainTabHook 去抖 */
    static void selectSegment(Activity a, int idx) {
        if (MainTabHook.newBar) {
            NewBar.selectItem(a, idx == 2);
            return;
        }
        View picker = a.findViewById(id(a, "sliding_date_picker"));
        if (picker == null) {
            Logx.w(T, "sliding_date_picker 不存在");
            return;
        }
        Object seg = Ref.callAny(picker, "getSegmentPicker", "getF16532h");
        if (seg == null) {
            Logx.w(T, "segment picker 取不到");
            return;
        }
        Object v = Ref.call(seg, Ref.methodOf(seg.getClass(), "selectSegmentAt", int.class), idx);
        Logx.i(T, "segment → " + idx + (v == null ? "" : " ret=" + v));
    }

    private static int id(Context c, String name) {
        return c.getResources().getIdentifier(name, "id", c.getPackageName());
    }

    private static final class ButtonMaterial {
        private final ViewGroup wrapper;
        private final View shadow;
        private final int oldVisibility;
        private final ButtonMaterialView overlay;
        private boolean released;

        private ButtonMaterial(ViewGroup wrapper, View shadow) {
            this.wrapper = wrapper;
            this.shadow = shadow;
            oldVisibility = shadow.getVisibility();
            overlay = new ButtonMaterialView(wrapper.getContext(), this);
            wrapper.addView(overlay, 0,
                    new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
            shadow.setVisibility(View.INVISIBLE);
            Logx.i(T, "底栏圆钮启用 COUI-Kit 凝光 → " + wrapper.getResources()
                    .getResourceEntryName(wrapper.getId()));
        }

        static ButtonMaterial sync(Activity activity, ButtonMaterial current, String idName) {
            View view = activity.findViewById(id(activity, idName));
            if (!(view instanceof ViewGroup group)) {
                if (current != null) current.release();
                Logx.w(T, "COUI-Kit 底栏材质控件不存在: " + idName);
                return null;
            }
            if (current != null && current.wrapper == group && !current.released) return current;
            if (current != null) current.release();
            View shadow = group.findViewById(id(activity, "shadow_view"));
            if (shadow == null) {
                Logx.w(T, "COUI-Kit 底栏材质缺少 shadow_view: " + idName);
                return null;
            }
            try {
                return new ButtonMaterial(group, shadow);
            } catch (RuntimeException | LinkageError failure) {
                Logx.w(T, "COUI-Kit 底栏材质安装失败，保留宿主圆钮: " + failure);
                return null;
            }
        }

        void failed() {
            if (!released) materialFailed(this);
        }

        void release() {
            if (released) return;
            released = true;
            overlay.releaseMaterial();
            if (shadow.getParent() != null) shadow.setVisibility(oldVisibility);
            if (overlay.getParent() instanceof ViewGroup parent) parent.removeView(overlay);
        }
    }

    private static final class ButtonMaterialView extends View {
        private final ButtonMaterial binding;
        private final RectF bounds = new RectF();
        private final Path clip = new Path();
        private LegacyNingGuangSurface material;
        private boolean released;

        ButtonMaterialView(Context context, ButtonMaterial binding) {
            super(context);
            this.binding = binding;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            setClickable(false);
            setFocusable(false);
            setWillNotDraw(false);
            setBackground(new GradientDrawable() {{
                setShape(GradientDrawable.OVAL);
                setColor(android.graphics.Color.TRANSPARENT);
            }});
            setClipToOutline(true);
            setDuplicateParentStateEnabled(true);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (released || Build.VERSION.SDK_INT < 33) return;
            try {
                material = new LegacyNingGuangSurface(this, -1f, binding::failed);
            } catch (RuntimeException | LinkageError failure) {
                Logx.w(T, "COUI-Kit 底栏凝光初始化失败: " + failure);
                binding.failed();
            }
        }

        @Override
        protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            super.onSizeChanged(width, height, oldWidth, oldHeight);
            bounds.set(0, 0, width, height);
            clip.reset();
            if (width > 0 && height > 0)
                clip.addRoundRect(bounds, Math.min(width, height) / 2f,
                        Math.min(width, height) / 2f, Path.Direction.CW);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (material == null || released || !canvas.isHardwareAccelerated()) return;
            int save = canvas.save();
            try {
                canvas.clipPath(clip);
                material.draw(canvas);
            } catch (RuntimeException | LinkageError | OutOfMemoryError failure) {
                Logx.w(T, "COUI-Kit 底栏凝光绘制失败: " + failure);
                binding.failed();
            } finally {
                canvas.restoreToCount(save);
            }
        }

        void releaseMaterial() {
            if (released) return;
            released = true;
            if (material != null) material.release();
            material = null;
        }

        @Override
        protected void onDetachedFromWindow() {
            if (material != null) material.release();
            material = null;
            super.onDetachedFromWindow();
        }
    }
}





