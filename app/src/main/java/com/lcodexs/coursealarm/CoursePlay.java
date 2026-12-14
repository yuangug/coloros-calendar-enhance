package com.lcodexs.coursealarm;

import android.app.Activity;
import android.app.ActivityManager;
import android.graphics.*;
import android.hardware.*;
import android.view.*;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import java.util.List;

/** Lifetime is exactly one visible table session. The host adapter and events stay untouched. */
final class CoursePlay implements SensorEventListener, Choreographer.FrameCallback {
    final RectF bounds;
    private final Activity activity;
    private final View table;
    private final CourseSurfaceRenderer.SurfaceLayer layer;
    private final GlassScene scene;
    private final CouiKitCourseMaterial compat;
    private final Path outlines=new Path();
    private final Paint rim=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable finished;
    private final SensorManager sensors;
    private final OnBackInvokedCallback back = this::restore;
    private final Choreographer clock=Choreographer.getInstance();
    private final Pose[] poses;
    private final JellyWorld jelly;
    private final PoolEffect pool;
    private final SwimmingText school;
    private final float dp;
    private float age,restoring=-1,remaining,poolAlpha;
    private long lastFrame,nextFrame;
    private boolean posted,closed,backInstalled,initialized,settled;
    private float slowX,slowY,gx,gy=1090,shakeX,shakeY;

    CoursePlay(Activity activity, View table, CourseSurfaceRenderer.SurfaceLayer layer, GlassScene scene,
               CouiKitCourseMaterial compat,RectF bounds,List<CourseSurfaceRenderer.Card> cards,
               boolean liquid,Runnable finished) {
        this.activity=activity; this.table=table; this.layer=layer; this.scene=scene; this.compat=compat;
        this.bounds=bounds; this.finished=finished;
        dp=activity.getResources().getDisplayMetrics().density;
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(1.35f*dp);
        rim.setColor(0x240c1528);
        sensors=activity.getSystemService(SensorManager.class);
        poses=new Pose[cards.size()];
        CourseShape[] shapes=new CourseShape[poses.length];
        for(int i=0;i<poses.length;i++) {
            Pose p=poses[i]=new Pose(cards.get(i));
            shapes[i]=new CourseShape((p.cx-bounds.left)/dp,(p.cy-bounds.top)/dp,
                    p.rect.width()/dp,p.rect.height()/dp,p.card.courseColor);
        }
        float w=bounds.width()/dp,h=bounds.height()/dp;
        jelly=liquid ? null : new JellyWorld(w,h,shapes);
        if(liquid) {
            ActivityManager am=activity.getSystemService(ActivityManager.class);
            int budget=am!=null&&am.isLowRamDevice()?360:Math.min(860,Math.round(400+w*h/760));
            pool=new PoolEffect(new GlassFlow(w,h,shapes,budget),bounds,dp);
        } else pool=null;
        school=pool==null?null:new SwimmingText(pool,poses,dp);
    }

    void start() {
        try {
            activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_OVERLAY,back);
            backInstalled=true;
        } catch(RuntimeException error) { Logx.w(CourseAlarmEntry.TAG,"彩蛋返回手势: "+error); }
        try {
            Sensor accel=sensors==null?null:sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            if(accel!=null) sensors.registerListener(this,accel,16_667);
        } catch(RuntimeException error) { Logx.w(CourseAlarmEntry.TAG,"彩蛋仅使用屏幕重力: "+error); }
        for(Pose p:poses) p.card.pose=p;
        layer.play=this;
        layer.invalidate();
        schedule();
        Logx.i(CourseAlarmEntry.TAG,"彩蛋开始 "+(pool==null?"果冻":"液体")+" cards="+poses.length);
    }

    @Override public void onAccuracyChanged(Sensor sensor,int accuracy) { }
    @Override public void onSensorChanged(SensorEvent event) {
        if(closed || restoring>=0) return;
        float a=event.values[0],b=event.values[1],x=a,y=b;
        if(!Float.isFinite(a)||!Float.isFinite(b)) return;
        Display display=table.getDisplay();
        switch(display==null ? 0 : display.getRotation()) {
            case Surface.ROTATION_90 -> { x=-b; y=a; }
            case Surface.ROTATION_180 -> { x=-a; y=-b; }
            case Surface.ROTATION_270 -> { x=b; y=-a; }
        }
        if(!initialized) { slowX=x; slowY=y; initialized=true; }
        slowX+=(x-slowX)*.105f; slowY+=(y-slowY)*.105f;
        float magnitude=(float)Math.hypot(slowX,slowY);
        float gain=110* Math.min(1,9.81f/Math.max(.01f,magnitude));
        float dx=-slowX*gain, dy=slowY*gain;
        if(magnitude<2) dy+=1090*(1-magnitude*.5f);
        float kickX=slowX-x,kickY=y-slowY;
        boolean tilt=Math.abs(dx-gx)+Math.abs(dy-gy)>40;
        boolean shake=kickX*kickX+kickY*kickY>.65f;
        if(settled && !shake && !tilt) return;
        gx=dx; gy=dy;
        if(shake) {
            shakeX=Math.max(-4800,Math.min(4800,kickX*295));
            shakeY=Math.max(-4800,Math.min(4800,kickY*295));
        }
        if(settled || !posted) {
            settled=false;
            if(jelly!=null) jelly.wake(); else pool.flow.wake();
            lastFrame=nextFrame=0;
            schedule();
        }
    }

    private void schedule() {
        if(posted||closed) return;
        posted=true;
        clock.postFrameCallback(this);
    }

    void restore() {
        if(closed || restoring>=0) return;
        restoring=0;
        lastFrame=nextFrame=0;
        schedule();
    }

    void close() {
        if(closed) return;
        closed=true;
        clock.removeFrameCallback(this);
        if(sensors!=null) sensors.unregisterListener(this);
        if(backInstalled) try { activity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(back); }
        catch(RuntimeException ignored) { }
        for(Pose p:poses) {
            if(p.face!=null) p.face.discardDisplayList();
            p.card.pose=null;
            p.card.setAlpha(1);
            p.card.foreground.setAlpha(1);
            p.card.invalidate();
        }
        if(pool!=null) { school.release(); pool.release(); }
        layer.play=null;
        layer.invalidate();
        finished.run();
        Logx.i(CourseAlarmEntry.TAG,"彩蛋结束，已释放传感器与绘制层");
    }

    @Override public void doFrame(long now) {
        posted=false;
        if(closed) return;
        // ViewGroupOverlay has no normal ViewParent chain, so its isShown() can be false on COUI.
        if(!table.isAttachedToWindow() || table.getWindowVisibility()!=View.VISIBLE || !table.isShown()) {
            close(); return;
        }
        // Two 120 Hz solver steps per visual frame on fast displays. Keep the fractional
        // remainder so a 119.9 Hz panel doesn't inadvertently drop to 40 fps.
        if(now+1_200_000L<nextFrame) { schedule(); return; }
        nextFrame=(nextFrame==0 || now-nextFrame>9_000_000L ? now : nextFrame)+16_666_667L;
        try {
            float dt=lastFrame==0?1/60f:Math.min(.05f,(now-lastFrame)*1e-9f);
            lastFrame=now;
            boolean updateWater=!settled || restoring>=0;
            if(restoring<0 && !settled) {
                remaining+=dt;
                while(!settled && remaining>=JellyWorld.STEP) {
                    float ax=gx+shakeX,ay=gy+shakeY;
                    settled=jelly!=null ? jelly.step(ax,ay) : pool.flow.step(ax,ay);
                    shakeX*=.87f; shakeY*=.87f;
                    age+=JellyWorld.STEP; remaining-=JellyWorld.STEP;
                }
                if(settled) remaining=0;
            } else if(restoring>=0) {
                restoring+=dt/(pool==null?.65f:.9f);
                if(restoring>=1) { close(); return; }
            }
            if(jelly!=null) {
                float home=restoring<0?0:1-(float)(Math.exp(-5.6f*restoring)*Math.cos(8*restoring));
                for(int i=0;i<poses.length;i++) poses[i].move(jelly.bodies[i],home);
            } else {
                float home=ease(restoring/.8f);
                poolAlpha=ease((age-.08f)/.23f)*(1-ease((restoring-.69f)/.28f));
                if (updateWater) pool.update(home);
                if (restoring<0) school.update(dt);
                for(Pose p:poses) if (p.card.getAlpha()!=1-poolAlpha) {
                    p.card.setAlpha(1-poolAlpha);
                    p.card.invalidate();
                }
            }
            // Native 17 materials track the child transforms directly.
            if(pool!=null || compat!=null) layer.invalidate();
            if(!settled || school!=null || restoring>=0) schedule();
        } catch(RuntimeException | LinkageError error) {
            Logx.w(CourseAlarmEntry.TAG,"彩蛋恢复: "+error);
            close();
        }
    }

    boolean drawJellies(Canvas canvas) {
        if(jelly==null || compat==null || closed || poses[0].body==null) return false;
        outlines.rewind();
        for(Pose p:poses) outlines.addPath(p.outline,p.toRoot);
        canvas.drawPath(outlines,rim);
        int save=canvas.save();
        canvas.clipPath(outlines);
        compat.drawBackdrop(canvas);
        canvas.restoreToCount(save);
        for(Pose p:poses) {
            int local=canvas.save();
            canvas.concat(p.toRoot);
            p.drawFace(canvas);
            canvas.restoreToCount(local);
        }
        return true;
    }

    void drawPool(Canvas canvas) {
        if(pool==null || closed) return;
        try {
            pool.draw(canvas,scene,poolAlpha);
            if(poolAlpha>0) school.draw(canvas,bounds,ease(restoring/.8f),poolAlpha);
        }
        catch(RuntimeException error) {
            Logx.w(CourseAlarmEntry.TAG,"玻璃液面不可用: "+error);
            layer.post(this::close);
        }
    }

    private static float ease(float x) { x=Math.max(0,Math.min(1,x)); return x*x*(3-2*x); }

    final class Pose {
        final CourseSurfaceRenderer.Card card;
        final RectF rect;
        final float cx,cy;
        final Paint glint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix motion=new Matrix();
        private final Matrix initial;
        private final Matrix toRoot=new Matrix();
        private final Path outline=new Path();
        private RenderNode face;
        private boolean lit;
        private JellyWorld.Body body;
        Pose(CourseSurfaceRenderer.Card card) {
            this.card=card;
            initial=new Matrix(card.cardToRoot);
            rect=new RectF(0,0,card.getWidth(),card.getHeight());
            card.cardToRoot.mapRect(rect);
            cx=rect.centerX(); cy=rect.centerY();
            glint.setStrokeWidth(1.6f*dp); glint.setColor(Color.WHITE);
            glint.setStyle(Paint.Style.STROKE);
        }
        void move(JellyWorld.Body b,float home) {
            body=b;
            float travel=1-home;
            float sx=1+(b.sx-1)*travel,sy=1+(b.sy-1)*travel;
            float x=bounds.left+b.x*dp, y=bounds.top+b.y*dp;
            float fitX=1+(b.halfW*2*dp/rect.width()-1)*travel;
            float fitY=1+(b.halfH*2*dp/rect.height()-1)*travel;
            motion.setTranslate(-cx,-cy);
            motion.postScale(sx*fitX,sy*fitY);
            motion.postSkew(b.shear*travel,0);
            motion.postRotate((float)Math.toDegrees(Math.IEEEremainder(b.angle,Math.PI*2))*travel);
            motion.postTranslate(cx+(x-cx)*travel,cy+(y-cy)*travel);
            if(compat!=null) {
                toRoot.setConcat(motion,initial);
                float w=card.getWidth(),h=card.getHeight();
                float bulge=Math.min(w,h)*Math.abs(sx-sy)*.15f;
                float r=Math.min(Math.min(w,h)*.46f,card.radius+bulge);
                float u=sx>sy?bulge:0,v=sy>sx?bulge:0;
                // Let the soft sides swell at mid-height, keeping the collision extents.
                outline.rewind();
                outline.moveTo(r,v);
                outline.quadTo(w*.5f,-v,w-r,v);
                outline.quadTo(w-u,v,w-u,r);
                outline.quadTo(w+u,h*.5f,w-u,h-r);
                outline.quadTo(w-u,h-v,w-r,h-v);
                outline.quadTo(w*.5f,h+v,r,h-v);
                outline.quadTo(u,h-v,u,h-r);
                outline.quadTo(-u,h*.5f,u,r);
                outline.quadTo(u,v,r,v);
                outline.close();
                return;
            }
            card.cardToRoot.setConcat(motion,initial);
            card.setAnimationMatrix(card.cardToRoot);
            boolean nextLit=b.light>.025f;
            if(lit || nextLit) card.invalidate();
            lit=nextLit;
        }
        void transform(Matrix base) {
            if(body!=null && compat==null) base.postConcat(motion);
        }

        void drawFace(Canvas canvas) {
            if(face==null) {
                face=new RenderNode("jelly-edge-and-ink");
                face.setPosition(0,0,card.getWidth(),card.getHeight());
                face.setUseCompositingLayer(true,null);
            }
            if(!face.hasDisplayList()) {
                RecordingCanvas recorder=face.beginRecording();
                try {
                    card.compatSurface.drawEdge(recorder,card.getWidth(),card.getHeight());
                    recorder.drawRenderNode(card.foreground);
                } finally { face.endRecording(); }
            }
            canvas.clipPath(outline);
            canvas.drawRenderNode(face);
            highlight(canvas);
        }
        void foreground(Canvas canvas) {
            if(body!=null) highlight(canvas);
            // One transform for the entire jelly, including every line of text.
            canvas.drawRenderNode(card.foreground);
        }
        private void highlight(Canvas canvas) {
            float w=card.getWidth(),h=card.getHeight();
            if(body.light>.025f) {
                int save=canvas.save();
                float x=w*(.5f+.49f*body.lightX),y=h*(.5f+.49f*body.lightY);
                canvas.clipRect(x-w*.44f,y-h*.44f,x+w*.44f,y+h*.44f);
                glint.setAlpha((int)(body.light*190));
                canvas.drawRoundRect(dp,dp,w-dp,h-dp,card.radius,card.radius,glint);
                canvas.restoreToCount(save);
            }
        }
    }
}
