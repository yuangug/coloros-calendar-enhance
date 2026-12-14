package com.lcodexs.coursealarm;

import java.util.Arrays;

/** Pool of equal-volume particles with short-range density, viscosity and cohesion constraints. */
final class GlassFlow {
    final int count;
    final float width, height, gap;
    final float[] x,y,homeX,homeY;
    final int[] color;
    private final float[] vx,vy,oldX,oldY,pressure,release;
    final int[] first;
    private final int[] grid,link;
    private final int cols;
    private final float range;
    private float age,quiet;

    GlassFlow(float width,float height,CourseShape[] cards,int budget) {
        this.width=width; this.height=height;
        float area=0;
        for(CourseShape a:cards) area+=a.width()*a.height();
        gap=Math.max(5.5f,(float)Math.sqrt(area/budget));
        range=gap*2.12f;
        cols=(int)(width/range)+3;
        grid=new int[cols*((int)(height/range)+3)];
        Arrays.fill(grid,-1);
        int n=0;
        for(CourseShape a:cards) n+=cells(a.width())*cells(a.height());
        count=n;
        x=new float[n]; y=new float[n]; homeX=new float[n]; homeY=new float[n];
        vx=new float[n]; vy=new float[n]; oldX=new float[n]; oldY=new float[n];
        color=new int[n]; release=new float[n]; pressure=new float[n]; link=new int[n];
        int i=0,course=0;
        first=new int[cards.length+1];
        for(CourseShape card:cards) {
            first[course++]=i;
            int across=cells(card.width()), down=cells(card.height());
            for(int row=0;row<down;row++) for(int col=0;col<across;col++,i++) {
                float u=(col+.5f)/across, v=(row+.5f)/down;
                x[i]=homeX[i]=card.x()+(u-.5f)*card.width();
                y[i]=homeY[i]=card.y()+(v-.5f)*card.height();
                // Tear from the bottom centre before releasing the top edge.
                release[i]=.12f+.25f*(1-v)+.13f*Math.abs(u-.5f);
                vx[i]=(0.5f-u)*26; vy[i]=18*v;
                color[i]=card.color();
            }
        }
        first[course]=i;
    }

    private int cells(float size) { return Math.max(1,Math.round(size/gap)); }
    void wake() { quiet=0; }
    float speedX(int i) { return vx[i]; }
    float speedY(int i) { return vy[i]; }

    /** Sample the same spatial bins used by the pressure solver. No per-probe allocations. */
    boolean sample(float px,float py,float[] velocity,int offset) {
        int center=bin(px,py);
        float weight=0,ux=0,uy=0;
        for(int row=-cols;row<=cols;row+=cols) for(int col=-1;col<=1;col++) {
            for(int j=grid[center+row+col];j>=0;j=link[j]) {
                float dx=x[j]-px,dy=y[j]-py;
                float f=1-(dx*dx+dy*dy)/(range*range);
                if(f<=0) continue;
                float w=f*f;
                weight+=w;
                ux+=w*vx[j]; uy+=w*vy[j];
            }
        }
        if(weight<.025f) return false;
        velocity[offset]=ux/weight; velocity[offset+1]=uy/weight;
        return true;
    }

    boolean step(float gx,float gy) {
        age+=JellyWorld.STEP;
        float dt=JellyWorld.STEP;
        for(int i=0;i<count;i++) {
            oldX[i]=x[i]; oldY[i]=y[i];
            if (age<release[i]) continue;
            x[i]=bound(x[i]+(vx[i]+gx*dt)*dt,width);
            y[i]=bound(y[i]+(vy[i]+gy*dt)*dt,height);
        }
        for(int pass=0;pass<2;pass++) {
            Arrays.fill(grid,-1);
            Arrays.fill(pressure,0);
            for(int i=0;i<count;i++) {
                if (age<release[i]) continue;
                int bin=bin(x[i],y[i]);
                link[i]=grid[bin]; grid[bin]=i;
            }
            pairs(false);
            for(int i=0;i<count;i++) pressure[i]=Math.max(-.021f,Math.min(.23f,(pressure[i]-1.43f)*.115f));
            pairs(true);
        }
        float energy=0;
        for(int i=0;i<count;i++) {
            if(age<release[i]) continue;
            x[i]=bound(x[i],width); y[i]=bound(y[i],height);
            vx[i]=speed(x[i]-oldX[i]);
            vy[i]=speed(y[i]-oldY[i]);
            energy+=vx[i]*vx[i]+vy[i]*vy[i];
        }
        quiet=age>1 && energy<count*23 ? quiet+dt : 0;
        if(quiet<=.6f) return false;
        Arrays.fill(vx,0); Arrays.fill(vy,0);
        return true;
    }

    private float speed(float distance) { return Math.max(-1050,Math.min(1050, distance*.991f/JellyWorld.STEP)); }
    private float bound(float v,float limit) { return Math.max(.38f*gap,Math.min(limit-.38f*gap,v)); }
    private int bin(float px,float py) {
        return 1+Math.max(0,(int)(Math.min(width,px)/range))+
                (1+Math.max(0,(int)(Math.min(height,py)/range)))*cols;
    }

    private void pairs(boolean solve) {
        for(int i=0;i<count;i++) {
            if(age<release[i]) continue;
            int center=bin(x[i],y[i]);
            for(int row=-cols;row<=cols;row+=cols) for(int k=-1;k<=1;k++) {
                for(int j=grid[center+row+k]; j>i; j=link[j]) {
                    float dx=x[j]-x[i],dy=y[j]-y[i], square=dx*dx+dy*dy;
                    if(square>=range*range) continue;
                    if(square<.0001f) { dx=.01f; dy=0; square=.0001f; }
                    float d=(float)Math.sqrt(square), q=1-d/range;
                    if (!solve) {
                        pressure[i]+=q*q; pressure[j]+=q*q;
                        continue;
                    }
                    float push=(pressure[i]+pressure[j])*q*gap + .39f*Math.max(0,.89f*gap-d);
                    float visc=.055f*q*JellyWorld.STEP;
                    float fx=dx*push/d+(vx[i]-vx[j])*visc;
                    float fy=dy*push/d+(vy[i]-vy[j])*visc;
                    x[i]-=fx; y[i]-=fy; x[j]+=fx; y[j]+=fy;
                }
            }
        }
    }
}
