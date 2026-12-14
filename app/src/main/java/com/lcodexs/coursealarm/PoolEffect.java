package com.lcodexs.coursealarm;

import android.graphics.*;
import java.util.Arrays;

/** One glass surface, regardless of the number of droplets. Only the small dye field is uploaded. */
final class PoolEffect {
    private static final String GLASS = """
        uniform shader source;
        uniform shader dye;
        uniform float2 scale;
        uniform float2 extent;
        uniform float dp;
        half4 main(float2 p) {
            float2 q = p * scale;
            half4 ink = dye.eval(q);
            float depth = float(ink.a);
            if (depth < 0.18) return half4(0);
            float2 a = float2(1.1, 0.0);
            float2 grad = float2(dye.eval(q-a).a-dye.eval(q+a).a,
                                 dye.eval(q-a.yx).a-dye.eval(q+a.yx).a);
            float3 n = normalize(float3(grad * 2.2, 1.0));
            float rim = 1.0-smoothstep(0.23,0.69,depth);
            float2 uv = clamp(p-n.xy*dp*(6.0+12.0*rim),float2(0.5),extent-0.5);
            float3 bg = float3(source.eval(uv).rgb);
            float3 tint = float3(ink.rgb)/max(0.01,depth);
            float3 glass = mix(bg,tint,0.035+depth*0.09);
            float spec = pow(max(0.0,dot(n,normalize(float3(-0.44,-0.74,0.48)))),10.0);
            glass = glass*(1.0-0.14*rim) + 0.045*rim + 0.50*spec + 0.13*pow(1.0-n.z,2.0);
            float alpha = smoothstep(0.18,0.31,depth);
            return half4(half3(clamp(glass,0.0,1.0))*half(alpha),half(alpha));
        }
        """;
    final GlassFlow flow;
    private final int cols, rows;
    private final float scale;
    private final RectF bounds;
    private final float[] density,red,green,blue;
    private final int[] pixels;
    private final Bitmap[] maps = new Bitmap[3];
    private int front;
    private final RuntimeShader shader = new RuntimeShader(GLASS);
    private final RenderNode pool = new RenderNode("course-fluid-glass");
    private int lastGeneration = -1;

    PoolEffect(GlassFlow flow, RectF bounds, float dp) {
        this.flow=flow; this.bounds=bounds;
        scale=Math.min(.48f,3.2f/flow.gap);
        cols=(int)Math.ceil(flow.width*scale);
        rows=(int)Math.ceil(flow.height*scale);
        int size=cols*rows;
        density=new float[size]; red=new float[size]; green=new float[size]; blue=new float[size];
        pixels=new int[size];
        for(int i=0;i<maps.length;i++) maps[i]=Bitmap.createBitmap(cols,rows,Bitmap.Config.ARGB_8888);
        int w=Math.round(bounds.width()), h=Math.round(bounds.height());
        pool.setPosition(0,0,w,h);
        shader.setFloatUniform("extent",w,h);
        shader.setFloatUniform("scale",scale/dp,scale/dp);
        shader.setFloatUniform("dp",dp);
    }

    float depth(float x,float y) {
        if (x<0 || x>=flow.width || y<0 || y>=flow.height) return 0;
        return density[(int)(y*scale)*cols+(int)(x*scale)];
    }

    void update(float home) {
        Arrays.fill(density,0); Arrays.fill(red,0); Arrays.fill(green,0); Arrays.fill(blue,0);
        float radius=flow.gap*scale*1.54f, inverse=1/(radius*radius);
        for(int i=0;i<flow.count;i++) {
            float x=(flow.x[i]+(flow.homeX[i]-flow.x[i])*home)*scale-.5f;
            float y=(flow.y[i]+(flow.homeY[i]-flow.y[i])*home)*scale-.5f;
            int l=Math.max(0,(int)(x-radius)),r=Math.min(cols-1,(int)(x+radius));
            int t=Math.max(0,(int)(y-radius)),b=Math.min(rows-1,(int)(y+radius));
            int color=flow.color[i];
            for(int v=t;v<=b;v++) for(int u=l;u<=r;u++) {
                float f=1-((u-x)*(u-x)+(v-y)*(v-y))*inverse;
                if(f<=0) continue;
                int j=v*cols+u;
                float k=f*f;
                density[j]+=k; red[j]+=k*((color>>16)&255);
                green[j]+=k*((color>>8)&255); blue[j]+=k*(color&255);
            }
        }
        for(int i=0;i<pixels.length;i++) {
            float d=density[i];
            pixels[i]=d<.01f?0:Math.min(255,(int)(d*95))<<24 |
                    (int)(red[i]/d)<<16 | (int)(green[i]/d)<<8 | (int)(blue[i]/d);
        }
        Bitmap bitmap=maps[front++%maps.length];
        bitmap.setPixels(pixels,0,cols,0,0,cols,rows);
        BitmapShader field=new BitmapShader(bitmap,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
        field.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
        shader.setInputShader("dye",field);
        pool.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader,"source"));
    }

    void draw(Canvas canvas,GlassScene scene,float alpha) {
        if(alpha<=0) return;
        if(lastGeneration!=scene.generation || !pool.hasDisplayList()) {
            RecordingCanvas c=pool.beginRecording();
            try { c.translate(-bounds.left,-bounds.top); c.drawRenderNode(scene.node); }
            finally { pool.endRecording(); }
            lastGeneration=scene.generation;
        }
        pool.setAlpha(alpha);
        int save=canvas.save();
        canvas.translate(bounds.left,bounds.top);
        canvas.drawRenderNode(pool);
        canvas.restoreToCount(save);
    }

    void release() {
        pool.setRenderEffect(null);
        pool.discardDisplayList();
        // HWUI can still hold shaders referencing a previous frame.
        Arrays.fill(maps,null);
    }
}
