/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Adapted from ItosEO/COUI-Kit @ 184aa40dc562a3d8689ebb442186b17452b9705c:
 * NavigationBar.kt, CouiFloatingSurfaces.kt and CouiEdge.kt.
 */
package com.lcodexs.coursealarm;

import android.graphics.*;

/** One filtered, text-free background per page. Each visible surface samples it in root coordinates. */
@android.annotation.TargetApi(33)
final class CouiKitCourseMaterial {
    private final RenderNode background = new RenderNode("COUI-Kit course backdrop");
    private int generation = -1;
    private boolean dark;

    void prepare(GlassScene scene, boolean night) {
        if (generation == scene.generation && dark == night && background.hasDisplayList()) return;
        if (generation < 0 || dark != night) {
            // NavigationBar's two color filters, in order. Record at half resolution;
            // the 25 px blur is in physical screen pixels, not dp.
            RenderEffect blur = RenderEffect.createBlurEffect(12.5f, 12.5f, Shader.TileMode.MIRROR);
            RenderEffect first = RenderEffect.createColorFilterEffect(new BlendModeColorFilter(
                    night ? 0x80666666 : 0xA3666666, night ? BlendMode.OVERLAY : BlendMode.COLOR_DODGE), blur);
            background.setRenderEffect(RenderEffect.createColorFilterEffect(new BlendModeColorFilter(
                    night ? 0xB3262626 : 0x80F0F0F0, BlendMode.LUMINOSITY), first));
        }
        background.setPosition(0, 0, (scene.node.getWidth() + 1) / 2, (scene.node.getHeight() + 1) / 2);
        RecordingCanvas canvas = background.beginRecording();
        try {
            canvas.scale(.5f, .5f);
            canvas.drawRenderNode(scene.node);
        } finally { background.endRecording(); }
        dark = night;
        generation = scene.generation;
    }

    void release() { background.discardDisplayList(); }

    /** Play layer: one filtered page sample behind the union of all moving outlines. */
    void drawBackdrop(Canvas canvas) {
        int save=canvas.save();
        canvas.scale(2,2);
        canvas.drawRenderNode(background);
        canvas.restoreToCount(save);
    }

    final class Surface {
        private final Matrix rootToCard = new Matrix();
        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RuntimeShader contour = new RuntimeShader(CouiKitShaders.CONTOUR);

        Surface() { edge.setShader(contour); }

        void map(Matrix cardToRoot) {
            if (!cardToRoot.invert(rootToCard)) throw new IllegalArgumentException("课程材质矩阵不可逆");
            rootToCard.preScale(2f, 2f);
        }

        void resize(int width, int height, float radius, float bottomRadius, float density) {
            resize(width, height, radius, bottomRadius, density, false);
        }

        void resizeCompact(int width, int height, float radius, float bottomRadius, float density) {
            resize(width, height, radius, bottomRadius, density, true);
        }

        private void resize(int width, int height, float radius, float bottomRadius, float density,
                            boolean compact) {
            float x = width * .5f, y = height * .5f;
            contour.setFloatUniform("u_commonArray", new float[]{x, y, 0, 0, x, y, Math.min(radius, Math.min(x, y)), 2});
            contour.setFloatUniform("bottomRadius", Math.min(bottomRadius, Math.min(x, y)));
            float line = dark ? .8f : .25f;
            // CouiEdge.rectLineFadeForSize, for both falloffs extending beyond baseWidth.
            float sizeScale = compact ? Math.min(1f, Math.min(width, height) / (328f * density)) : 1f;
            float designWidth = 328f * density * sizeScale;
            float base = 2 * (328f * density * sizeScale + 60f * density * sizeScale);
            float perimeter = 2f * (width + height);
            float near = (width - designWidth + .15f * base) / perimeter;
            float far = (width - designWidth + .2f * base) / perimeter;
            float fade = .4f * base / perimeter;
            contour.setFloatUniform("u_edgeArray", new float[]{1, 1, 1, 2, 8, 2, 6, .7f * line, line,
                    near, near + fade, far, far + fade, 0, 4.46f, 1.1f});
            float scale = Math.max(1f, density) * .34f * sizeScale;
            contour.setFloatUniform("u_shadowArray", new float[]{1, 1, 1, dark ? .03f : .1f, 0, 0,
                    86 * scale, 0, 10 * scale, 1 + 60 * scale / width, 1 + 42 * scale / height, 4, .7f, scale, 1, 0});
        }

        /** The caller clips to the host course outline or detail panel path. */
        void draw(Canvas canvas, int width, int height) {
            int save = canvas.save();
            try {
                canvas.concat(rootToCard);
                canvas.drawRenderNode(background);
            } finally { canvas.restoreToCount(save); }
            drawEdge(canvas,width,height);
        }

        void drawEdge(Canvas canvas,int width,int height) {
            canvas.drawRect(0, 0, width, height, edge);
        }
    }
}
