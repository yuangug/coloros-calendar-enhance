package com.lcodexs.coursealarm;

import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.View;
import java.util.Random;

/** A silent, non-interactive layer between the theme scrim and the timetable. */
final class TermFireworks extends View {
    private static final int GOLD = 0, BLUE = 1, PINK = 2, WILLOW = 3;
    private static final int[] COLORS = {0xffffbd52,0xff5cd7ff,0xffff73d9,0xffad8cff};
    private final Random random = new Random();
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint[] haze = new Paint[COLORS.length];
    private final Paint sky = new Paint();
    private final Paint white = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;
    private final Shell[] shells = new Shell[10];
    private final int shade;
    private final Runnable wake = this::nextFrame;
    private final boolean premiere;
    private final Runnable firstDraw;
    private long epoch, next, lastDraw;
    private int index;
    private boolean stopped;
    final String key;

    // Times are launch times, not detonation times.
    // Launch ms, x and y in hundredths of the viewport, colour/shape, radius in % of width.
    private static final int[][] SHOW = {
        {0,28,43,GOLD,28}, {390,72,32,BLUE,31}, {990,49,58,PINK,34},
        {1550,19,61,BLUE,23}, {1830,81,56,PINK,26}, {2590,46,30,GOLD,40},
        {3450,31,44,WILLOW,36}, {3960,72,36,WILLOW,39}, {4880,52,59,BLUE,24},
        {5620,20,49,PINK,27}, {6260,52,30,WILLOW,45}, {6870,83,57,GOLD,23},
        {7410,26,63,BLUE,30}, {7690,72,65,PINK,31}, {8060,21,34,PINK,29},
        {8260,80,33,BLUE,30}, {8600,50,44,WILLOW,48}
    };

    TermFireworks(Context c, String key, boolean premiere, Runnable firstDraw) {
        super(c);
        this.key = key;
        this.premiere = premiere;
        this.firstDraw = firstDraw;
        shade=ThemeBg.isDarkBackground(c,ThemeStore.type(c))?75:142;
        dp = getResources().getDisplayMetrics().density;
        pen.setStrokeCap(Paint.Cap.ROUND);
        white.setColor(0xfffff7dd);
        white.setStrokeCap(Paint.Cap.ROUND);
        for(int i=0;i<haze.length;i++) {
            Paint glow=haze[i]=new Paint(Paint.ANTI_ALIAS_FLAG);
            int rgb=COLORS[i]&0xffffff;
            glow.setShader(new RadialGradient(0,0,1,
                    new int[]{0xffffffff,COLORS[i],rgb|0x55000000,rgb},
                    new float[]{0,.10f,.38f,1},Shader.TileMode.CLAMP));
        }
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setForceDarkAllowed(false);
        for (int i=0; i<shells.length; i++) shells[i] = new Shell();
    }

    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH) {
        if (h<=0) return;
        sky.setShader(new LinearGradient(0,0,0,h,
                new int[]{0x000d1238,0x000d1238,0xff071339,0xff160d32,0x000d1238},
                new float[]{0,.09f,.28f,.72f,1},Shader.TileMode.CLAMP));
    }

    void stop() {
        stopped = true;
        removeCallbacks(wake);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(wake);
        super.onDetachedFromWindow();
    }

    // Throttle invalidations, never skip painting after HWUI has opened a new display list.
    private void nextFrame() {
        if(stopped || !isShown() || getWindowVisibility()!=VISIBLE) return;
        if(SystemClock.uptimeMillis()-lastDraw<14) postOnAnimation(wake);
        else invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        if (stopped || !isShown() || getWindowVisibility() != VISIBLE) return;
        long now = SystemClock.uptimeMillis();
        if (epoch == 0) {
            epoch = now;
            firstDraw.run();
            if (stopped) return;
        }
        lastDraw=now;
        long elapsed = now - epoch;
        if (elapsed >= next) {
            boolean opening = premiere && index < SHOW.length;
            if(opening) {
                int[] cue=SHOW[index];
                shells[index%shells.length].launch(cue[0],cue[1]*.01f,cue[2]*.01f,cue[3],cue[4]*.01f);
            } else {
                float x=.26f+random.nextFloat()*.48f;
                shells[index%shells.length].launch(elapsed,x,.32f+.28f*random.nextFloat(),random.nextInt(4),.33f);
                // Companion bloom drifts into view behind the first shell.
                if(random.nextBoolean()) shells[(++index)%shells.length].launch(elapsed+540,
                        x<.5f?.72f:.28f,.43f+random.nextFloat()*.26f,random.nextInt(3),.19f);
            }
            index++;
            next = premiere && index < SHOW.length ? SHOW[index][0] : elapsed + 8000 + random.nextInt(10001);
        }
        float veil=0;
        for(Shell shell:shells) veil=Math.max(veil,shell.exposure(elapsed));
        if(veil>0) {
            sky.setAlpha((int)(shade*veil));
            canvas.drawRect(0,0,getWidth(),getHeight(),sky);
        }
        boolean active = false;
        for (Shell s : shells) active |= s.draw(canvas, elapsed);
        removeCallbacks(wake);
        if (active) postOnAnimation(wake);
        else postDelayed(wake, Math.max(1, next-elapsed)); // no idle drawing
    }

    private void halo(Canvas c, int color, float x, float y, float radius, int alpha) {
        if(alpha<=0 || radius<=0) return;
        Paint glow=haze[color];
        int save = c.save();
        c.translate(x,y); c.scale(radius,radius);
        glow.setAlpha(alpha); c.drawCircle(0,0,1,glow);
        c.restoreToCount(save);
    }

    private final class Shell {
        private final float[] vx = new float[144], vy = new float[144], life = new float[144];
        private final float[] trails=new float[144*4*6], dust=new float[144*2*6], heads=new float[144*2];
        private final float[] arc=new float[7], gravity=new float[7];
        private long launch = -1;
        private float px, py, size, climb, wind, end;
        private int color, count;
        private boolean willow;

        void launch(long at,float x,float y,int kind,float radius) {
            launch = at;
            px=x*getWidth(); py=y*getHeight();
            willow=kind==WILLOW;
            size=Math.min(getWidth(),getHeight())*radius;
            wind=(random.nextFloat()-.5f)*size*.14f;
            climb=1.27f+random.nextFloat()*.35f;
            end=willow?3.05f:2.42f;
            color=willow ? GOLD : kind;
            count=willow?144:radius>.25f?116:76;
            double phase = random.nextFloat()*Math.PI;
            for (int i=0; i<count; i++) {
                double angle=phase+i*2.399963;
                float shell=willow?.72f+random.nextFloat()*.46f:
                        kind==PINK?.82f+.19f*(float)Math.cos(5*angle):.95f+random.nextFloat()*.12f;
                float v=size*(i%4==0?.46f+.14f*random.nextFloat():shell);
                vx[i] = (float)Math.cos(angle)*v;
                vy[i] = (float)Math.sin(angle)*v-(willow?.22f*size:0);
                life[i]=(willow?1.95f:1.16f)+random.nextFloat()*(willow?1.05f:.81f);
            }
        }

        float exposure(long time) {
            if(launch<0 || time<launch) return 0;
            float t=(time-launch)*.001f;
            return Math.min(1,Math.min(t*1.6f,(climb+end-t)*1.25f));
        }

        private void ascend(Canvas c,float p) {
            float dx=(getWidth()*.5f-px)*.62f;
            float x=px+dx*p+wind*(float)Math.sin(p*Math.PI);
            float y=py+(getHeight()-py)*p*(.26f+.74f*p);
            pen.setColor(COLORS[GOLD]);
            float lastX=x,lastY=y;
            for(int j=1;j<=22;j++) {
                float f=p+j*.009f;
                float ax=px+dx*f+wind*(float)Math.sin(f*Math.PI);
                float ay=py+(getHeight()-py)*f*(.26f+.74f*f);
                pen.setStrokeWidth(dp*(1.8f-.07f*j)); pen.setAlpha(242-11*j);
                c.drawLine(lastX,lastY,ax,ay,pen);
                c.drawCircle(ax+(float)Math.sin(j*24+p*32)*dp*j*.46f,ay,dp*.8f,pen);
                lastX=ax; lastY=ay;
            }
            halo(c,GOLD,x,y,dp*14,216);
            white.setAlpha(250);
            c.drawCircle(x,y,dp*1.6f,white);
        }

        boolean draw(Canvas c, long time) {
            if (launch < 0) return false;
            float t = (time-launch)*.001f-climb;
            if (time<launch) return true;
            if (t>end) { launch=-1; return false; }
            if (t<0) { ascend(c,-t/climb); return true; }
            halo(c,color,px+wind*t,py,size*(.40f+t*.76f),(int)(170*(1-t/1.65f)));
            if(t<.27f) {
                float flash=1-t/.27f;
                halo(c,GOLD,px,py,size*.54f*flash,238);
                white.setAlpha((int)(238*flash)); white.setStrokeWidth(dp*1.1f);
                float ray=size*.29f*flash;
                c.drawLine(px-ray,py,px+ray,py,white);
                c.drawLine(px,py-ray*.4f,px,py+ray*.4f,white);
            }
            ring(c,t,false);
            if(t>.32f) ring(c,t-.32f,true);
            return true;
        }

        // Sample a particle's recent trajectory, not a straight chord. Submit all its
        // segments together with the other particles to avoid per-spark Paint hooks.
        private void ring(Canvas c,float t,boolean inner) {
            int tint=inner ? (color==GOLD?3:GOLD) : color;
            float g=size*(willow?.235f:.158f);
            for(int j=0;j<=6;j++) {
                float at=Math.max(0,t-j*(willow?.089f:.046f));
                arc[j]=1-(float)Math.exp(-at*(willow?1.97f:2.56f));
                gravity[j]=g*at*at;
            }
            int n=0,d=0,h=0;
            for(int i=inner?0:1;i<count;i+=inner?4:1) {
                if(!inner && i%4==0) continue;
                float remaining=life[i]-t;
                if(remaining<=0) continue;
                float drift=wind*t;
                float x=px+vx[i]*arc[0]+drift,y=py+vy[i]*arc[0]+gravity[0];
                float scintillation=(float)Math.sin(i*43+t*(13+i%11));
                if(remaining>.24f || scintillation>0) {
                    heads[h++]=x; heads[h++]=y;
                    if(i%7==0 && scintillation>.05f)
                        halo(c,tint,x,y,dp*(4+5*scintillation),(int)(195*scintillation));
                }
                for(int j=1;j<=6 && remaining>j*.105f;j++) {
                    float tx=px+vx[i]*arc[j]+drift,ty=py+vy[i]*arc[j]+gravity[j];
                    if(j<=2 || (willow && j<5)) {
                        trails[n++]=x; trails[n++]=y; trails[n++]=tx; trails[n++]=ty;
                    }
                    if(arc[j]>0 && (i*7+j*13+(int)(t*16))%5<2) {
                        dust[d++]=tx+scintillation*j*dp*.65f; dust[d++]=ty+dp*j*.9f;
                    }
                    x=tx; y=ty;
                }
            }
            float brightness=Math.min(1,(end-t)*1.3f);
            if(brightness<=0 || h==0) return;
            pen.setColor(COLORS[tint]);
            pen.setStrokeWidth(3.4f*dp); pen.setAlpha((int)(brightness*52));
            c.drawLines(trails,0,n,pen);
            pen.setStrokeWidth(dp*(willow?.93f:1.26f)); pen.setAlpha((int)(brightness*205));
            c.drawLines(trails,0,n,pen);
            pen.setStrokeWidth(dp*3.1f);
            c.drawPoints(heads,0,h,pen);
            white.setAlpha((int)(brightness*245)); white.setStrokeWidth(dp*1.66f);
            c.drawPoints(heads,0,h,white);
            white.setAlpha((int)(brightness*174)); white.setStrokeWidth(dp*1.16f);
            c.drawPoints(dust,0,d,white);
            if(!inner && t>.68f && t<1.67f) satellites(c,t-.68f);
        }

        private void satellites(Canvas c,float t) {
            int n=0;
            for(int i=1;i<count;i+=16) {
                float age=t-(i%5)*.053f;
                if(age<=0 || age>.76f) continue;
                float x=px+vx[i]*.84f+wind*t,y=py+vy[i]*.84f+size*(.09f+.27f*age*age);
                float radius=size*.128f*(1-(float)Math.exp(-5*age));
                if(age<.24f) halo(c,color,x,y,size*.17f,(int)(185*(1-age/.24f)));
                for(int k=0;k<9;k++) {
                    double a=k*.698132+i;
                    float u=(float)Math.cos(a)*radius,v=(float)Math.sin(a)*radius;
                    trails[n++]=x+.73f*u; trails[n++]=y+.73f*v;
                    trails[n++]=x+u; trails[n++]=y+v;
                }
            }
            white.setStrokeWidth(dp*.97f);
            white.setAlpha((int)(232*(1-t)));
            c.drawLines(trails,0,n,white);
        }
    }
}
