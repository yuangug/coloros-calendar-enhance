package com.lcodexs.coursealarm;

import android.graphics.*;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Each non-blank field swims on its own. Keep full strings, including repeated room/teacher names. */
final class SwimmingText {
    private static final Pattern LEGACY_PAIR=Pattern.compile("^(.+\\d)[\\s　]+([\\p{IsHan}]{2,4})$");
    private final ArrayList<Fish> school=new ArrayList<>();
    private final PoolEffect pool;
    private final GlassFlow water;
    private final float dp;
    private final Paint texture=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private float seconds;

    SwimmingText(PoolEffect pool,CoursePlay.Pose[] poses,float dp) {
        this.pool=pool; this.dp=dp; water=pool.flow;
        for(int i=0;i<poses.length;i++) {
            Object entity=poses[i].card.entity;
            String name=field(Ref.callName(entity,"getEvent"),"getTitle");
            if(name.isEmpty()) name=field(entity,"getCourseName");
            String room=field(entity,"getRoom"), teacher=field(entity,"getTeacher");
            // Some old imports have one "building+number teacher" display field.
            if(teacher.isEmpty()) {
                Matcher pair=LEGACY_PAIR.matcher(room);
                if(pair.matches()) { room=pair.group(1); teacher=pair.group(2); }
            }
            if(Boolean.TRUE.equals(Ref.callName(entity,"getNotThisWeek"))) name="非本周 · "+name;
            add(i,0,name);
            add(i,1,room);
            add(i,2,teacher);
        }
    }

    private static String field(Object item,String method) {
        Object value=Ref.callName(item,method);
        return value instanceof CharSequence s ? s.toString().trim() : "";
    }

    private void add(int course,int part,String text) {
        if(text.isEmpty()) return;
        int begin=water.first[course],n=water.first[course+1]-begin;
        int particle=begin+n*(part*2+1)/7;
        school.add(new Fish(text,particle,part,school.size()));
    }

    private final class Fish {
        final Bitmap label;
        final LetterRibbon ribbon;
        final int anchor;
        final float halfW,halfH,phase,pace;
        float x,y,vx,vy;

        Fish(String text,int anchor,int part,int number) {
            this.anchor=anchor;
            x=water.homeX[anchor]; y=water.homeY[anchor];
            phase=number*2.39996f;
            pace=.62f+.09f*(number%7);
            TextPaint ink=new TextPaint(Paint.ANTI_ALIAS_FLAG|Paint.SUBPIXEL_TEXT_FLAG);
            ink.setTextSize((part==0?11.5f:9.6f)*dp);
            ink.setTypeface(Typeface.create(part==0?"sans-serif-medium":"sans-serif",Typeface.NORMAL));
            int w=Math.max(1,(int)Math.ceil(Math.min(ink.measureText(text)+dp,Math.min(95,water.width*.38f)*dp)));
            StaticLayout layout=StaticLayout.Builder.obtain(text,0,text.length(),ink,w)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build();
            int pad=(int)Math.ceil(dp*1.6f);
            label=Bitmap.createBitmap(w+2*pad,layout.getHeight()+2*pad,Bitmap.Config.ARGB_8888);
            halfW=label.getWidth()/(2*dp); halfH=label.getHeight()/(2*dp);
            ribbon=new LetterRibbon(halfW,halfH,phase,pace);
            int dye=water.color[anchor];
            float[] hsv=new float[3];
            Color.colorToHSV(dye,hsv);
            hsv[1]=Math.min(.87f,hsv[1]*2+.37f);
            hsv[2]=part==0?.46f:.32f;
            Canvas c=new Canvas(label);
            c.translate(pad,pad);
            ink.setStrokeJoin(Paint.Join.ROUND);
            ink.setStrokeWidth(1.85f*dp);
            ink.setStyle(Paint.Style.STROKE);
            ink.setColor(0xe0ffffff);
            layout.draw(c);
            ink.setStyle(Paint.Style.FILL);
            ink.setColor(Color.HSVToColor(hsv));
            layout.draw(c);
            label.prepareToDraw();
        }

        void swim(float dt) {
            ribbon.ride(water,x,y,vx,vy,dt);
            if(seconds<.42f) {
                x=water.x[anchor]; y=water.y[anchor];
                vx=water.speedX(anchor); vy=water.speedY(anchor);
                return;
            }
            float angle=phase+seconds*.6f*pace+1.24f*(float)Math.sin(phase+seconds*.9f);
            float u=ribbon.flowX,v=ribbon.flowY;
            float drift=1/(1+(u*u+v*v)*.0008f);
            float speed=drift*(15+6*(float)Math.sin(seconds*1.9f+phase));
            float steering=1-(float)Math.exp(-dt*(20-16*drift));
            vx+=(u+speed*(float)Math.cos(angle)-vx)*steering;
            vy+=(v+speed*.72f*(float)Math.sin(angle)-vy)*steering;
            x+=vx*dt; y+=vy*dt;
            if(pool.depth(x,y)<.86f) rejoin(dt);
            float rim=water.gap*.5f,w=ribbon.extentX,h=ribbon.extentY;
            if(pool.depth(x+w,y)<.55f) vx-=130*dt;
            if(pool.depth(x-w,y)<.55f) vx+=130*dt;
            if(pool.depth(x,y+h+rim)<.55f) vy-=145*dt;
            if(pool.depth(x,y-h-rim)<.55f) vy+=145*dt;
        }

        void rejoin(float dt) {
            float nearest=Float.MAX_VALUE;
            int target=anchor;
            for(int i=0;i<water.count;i++) {
                float ax=water.x[i]-x, ay=water.y[i]-y;
                float d=ax*ax+ay*ay;
                if(d>=nearest) continue;
                if (pool.depth(water.x[i],water.y[i])<1.05f) d+=water.gap*water.gap*5;
                if(d<nearest) { nearest=d; target=i; }
            }
            float pull=Math.min(1,dt*17);
            x+=(water.x[target]-x)*pull; y+=(water.y[target]-y)*pull;
            vx+=(water.speedX(target)-vx)*pull; vy+=(water.speedY(target)-vy)*pull;
        }

        void confine() {
            float w=ribbon.extentX+1,h=ribbon.extentY+1;
            if((x<w && vx<0)||(x>water.width-w && vx>0)) vx*=-.25f;
            if((y<h && vy<0)||(y>water.height-h && vy>0)) vy*=-.25f;
            x=Math.max(w,Math.min(water.width-w,x));
            y=Math.max(h,Math.min(water.height-h,y));
        }

        void draw(Canvas c,float home) {
            if(home>0) ribbon.project(1-home,dp);
            int save=c.save();
            c.translate((x+(water.homeX[anchor]-x)*home)*dp,(y+(water.homeY[anchor]-y)*home)*dp);
            c.drawBitmapMesh(label,ribbon.cols,ribbon.rows,ribbon.vertices,0,null,0,texture);
            c.restoreToCount(save);
        }
    }

    void update(float dt) {
        seconds+=dt;
        for(int i=0;i<school.size();i++) {
            Fish a=school.get(i);
            a.swim(dt);
            a.ribbon.project(Math.min(1,seconds*3),dp);
        }
        for(int pass=0;pass<4;pass++) for(int i=0;i<school.size();i++) {
            Fish a=school.get(i);
            for(int j=i+1;j<school.size();j++) {
                Fish b=school.get(j);
                float dx=b.x-a.x,dy=b.y-a.y;
                float ix=a.ribbon.extentX+b.ribbon.extentX+3-Math.abs(dx);
                float iy=a.ribbon.extentY+b.ribbon.extentY+2-Math.abs(dy);
                if (ix<=0 || iy<=0) continue;
                if(ix<iy) {
                    float p=Math.copySign(ix*.42f,dx);
                    a.x-=p; b.x+=p;
                } else {
                    float p=Math.copySign(iy*.42f,dy);
                    a.y-=p; b.y+=p;
                }
            }
            a.confine();
        }
    }

    void draw(Canvas canvas,RectF bounds,float home,float alpha) {
        int save=canvas.save();
        canvas.translate(bounds.left,bounds.top);
        texture.setAlpha(Math.round(alpha*255));
        for(int i=0;i<school.size();i++) school.get(i).draw(canvas,home);
        canvas.restoreToCount(save);
    }

    void release() {
        school.clear();
    }
}
