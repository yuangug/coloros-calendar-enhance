/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * View/RenderNode port of ItosEO/COUI-Kit @ 184aa40dc562a3d8689ebb442186b17452b9705c:
 * CouiMenuBlur, CouiDialogDefaults, CouiDialogWindow, CouiContourPresets.
 */
package com.lcodexs.coursealarm;

import android.graphics.*;

/** Per-dialog Fast Kawase chain. Only the first node samples the owner window. */
@android.annotation.TargetApi(33)
final class CouiKitBlur {
    private final RenderNode[] passes = new RenderNode[10];
    private final RuntimeShader downsample = new RuntimeShader(CouiKitShaders.DOWNSAMPLE);
    private final RuntimeShader[] kawase = new RuntimeShader[9];
    private final RuntimeShader material = new RuntimeShader(CouiKitShaders.MATERIAL);
    private final RuntimeShader contour = new RuntimeShader(CouiKitShaders.CONTOUR);
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint filter = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF destination = new RectF();
    private final Matrix inverse = new Matrix();
    private int blurWidth, blurHeight;
    private boolean dark;

    CouiKitBlur() {
        for (int i = 0; i < passes.length; i++) {
            passes[i] = new RenderNode("COUI-Kit panel " + i);
            passes[i].setClipToBounds(true);
            if (i > 0) {
                RuntimeShader pass = kawase[i - 1] = new RuntimeShader(CouiKitShaders.KAWASE);
                // Keep each pass's uniforms independent. 200 is an engine level, not px.
                pass.setFloatUniform("in_blurOffset", i * ((200f - 10f) / 90f) / 8f);
            }
        }
        edge.setShader(contour);
    }

    private void configure(int w, int h, boolean night) {
        dark = night;
        blurWidth = w;
        blurHeight = h;
        passes[0].setPosition(0, 0, w * 4, h * 4);
        downsample.setFloatUniform("inputSize", w * 4f, h * 4f);
        passes[0].setRenderEffect(RenderEffect.createRuntimeShaderEffect(downsample, "child"));
        color("uMixColor", night ? 0x8C777777 : 0xDC909090);
        color("uBlendColor", night ? 0xB2292929 : 0x509F9F9F);
        material.setFloatUniform("uColorDodge", night ? 0 : 1);
        for (int i = 1; i < passes.length; i++) {
            RuntimeShader pass = kawase[i - 1];
            pass.setFloatUniform("inputSize", w, h);
            RenderEffect effect = RenderEffect.createRuntimeShaderEffect(pass, "child");
            if (i == passes.length - 1) {
                effect = RenderEffect.createChainEffect(
                        RenderEffect.createRuntimeShaderEffect(material, "content"), effect);
            }
            passes[i].setRenderEffect(effect);
            passes[i].setPosition(0, 0, w, h);
        }
    }

    private void color(String name, int color) {
        material.setFloatUniform(name, Color.red(color) / 255f, Color.green(color) / 255f,
                Color.blue(color) / 255f, Color.alpha(color) / 255f);
    }

    void record(Bitmap backdrop, int srcWidth, int srcHeight, Matrix panelToOwner,
                int width, int height, boolean night) {
        if (!panelToOwner.invert(inverse)) throw new IllegalArgumentException("面板矩阵不可逆");
        float[] axes = {width, 0, 0, height};
        panelToOwner.mapVectors(axes);
        int w = 2 * Math.max(1, (int) Math.ceil(Math.hypot(axes[0], axes[1]) / 16));
        int h = 2 * Math.max(1, (int) Math.ceil(Math.hypot(axes[2], axes[3]) / 16));
        boolean resized = w != blurWidth || h != blurHeight || night != dark;
        if (resized) configure(w, h, night);
        RecordingCanvas capture = passes[0].beginRecording();
        try {
            capture.drawColor(night ? 0xff1e1e1e : Color.WHITE);
            capture.save();
            capture.scale(w * 4f / width, h * 4f / height);
            capture.concat(inverse);
            destination.set(0, 0, srcWidth, srcHeight);
            capture.drawBitmap(backdrop, null, destination, filter);
            capture.restore();
            // The owner buffer doesn't include the dialog window's dim layer.
            capture.drawColor(night ? 0x99000000 : 0x33000000);
        } finally {
            passes[0].endRecording();
        }
        // The nine fixed display lists reference their predecessor by identity.
        for (int i = 1; i < passes.length; i++) {
            if (!resized && passes[i].hasDisplayList()) continue;
            RecordingCanvas pass = passes[i].beginRecording();
            try { pass.drawRenderNode(passes[i - 1]); }
            finally { passes[i].endRecording(); }
        }
    }

    boolean ready() {
        for (RenderNode pass : passes) if (!pass.hasDisplayList()) return false;
        return true;
    }

    void setContour(int width, int height, float radius, boolean roundBottom, float density, boolean night) {
        float halfW = width * .5f, halfH = height * .5f;
        radius = Math.min(radius, Math.min(halfW, halfH));
        contour.setFloatUniform("u_commonArray", new float[]{halfW, halfH, 0, 0, halfW, halfH, radius, 3});
        contour.setFloatUniform("bottomRadius", roundBottom ? radius : 0);

        float scale = Math.max(1f, density) * .34f;
        float w = width / scale, h = height / scale;
        float lineAlpha = night ? .3f : .6f;
        float factor = (night ? 2 : 4) * density / 10f;
        float solid = Math.max(2, 2 * factor);
        float[] line = {1, 1, 1, solid, solid + Math.max(2, 8 * factor), solid, solid * 2,
                .7f * lineAlpha, .6f * lineAlpha, 0, 0, 0, 0, 0, 4, .8f};
        // Dialog preset: both falloffs extend past the right edge of
        // the 600 x 200 reference rect. Keep the fade length constant.
        float perimeter = 2 * (w + h);
        line[9] = (w - 600 + .18f * 1600) / perimeter;
        line[10] = line[9] + .35f * 1600 / perimeter;
        line[11] = (w - 600 + .25f * 1600) / perimeter;
        line[12] = line[11] + .25f * 1600 / perimeter;
        contour.setFloatUniform("u_edgeArray", line);
        contour.setFloatUniform("u_shadowArray", new float[]{1, 1, 1, night ? .03f : .4f,
                0, 0, 120 * scale, 0, 20 * scale, 1 + 120 / w, 1 + 15 / h, 4, .9f, 20 * scale, 4, .7f});
    }

    void draw(Canvas canvas, int width, int height) {
        int save = canvas.save();
        try {
            canvas.scale((float) width / blurWidth, (float) height / blurHeight);
            canvas.drawRenderNode(passes[passes.length - 1]);
        } finally {
            canvas.restoreToCount(save);
        }
        canvas.drawRect(0, 0, width, height, edge);
    }

    void release() {
        for (RenderNode pass : passes) pass.discardDisplayList();
    }
}
