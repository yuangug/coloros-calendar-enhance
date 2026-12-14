package com.lcodexs.coursealarm;

/** Exercise the same dp/second solvers used by the Android drawing layer. */
public final class CoursePlayCheck {
    private static final CourseShape[] CARDS=new CourseShape[11];
    static {
        for(int i=0;i<CARDS.length;i++) CARDS[i]=new CourseShape(42+66*(i%5),75+148*(i/5),59,139,100+i);
    }
    private static void check(boolean condition,String what) {
        if(!condition) throw new AssertionError(what);
    }
    public static void main(String[] args) {
        JellyWorld j=new JellyWorld(360,600,CARDS);
        boolean hit=false,compressed=false,rebound=false,asymmetric=false,still=false;
        int steps=0;
        for(;steps<2400 && !still;steps++) {
            still=j.step(0,1080);
            for(var b:j.bodies) {
                hit|=b.light>.5f;
                compressed|=hit && b.sy<.83f;
                rebound|=compressed && b.vy<-70;
                asymmetric|=Math.abs(b.angle)>.38f;
                bounds(b);
            }
        }
        check(hit && compressed && rebound && asymmetric,"soft collision, rebound and spin");
        check(still,"resting jelly stops requesting frames");
        System.out.println("Jelly stack settled="+still+" steps="+steps);
        j.wake();
        float oldY=j.bodies[0].y;
        for(int i=0;i<50;i++) j.step(-420,-4100);
        check(j.bodies[0].y<oldY-30,"shake wakes and lifts the stack");
        for(int i=0;i<600;i++) {
            j.step(3200*(float)Math.sin(i*.142),2800*(float)Math.cos(i*.11));
            for(var b:j.bodies) bounds(b);
        }
        GlassFlow water=new GlassFlow(360,600,CARDS,520);
        LetterRibbon ribbon=new LetterRibbon(37,9,.55f,.8f);
        boolean turns=false,folds=false,sleeps=false;
        int id=water.first[4];
        for(int i=0;i<1800 && !sleeps;i++) {
            sleeps=water.step(0,1080);
            ribbon.ride(water,water.x[id],water.y[id],water.speedX(id),water.speedY(id),JellyWorld.STEP);
            ribbon.project(1,3);
            turns|=Math.abs(ribbon.roll)>.18f;
            folds|=Math.abs(ribbon.pitch)+Math.abs(ribbon.yaw)>.2f;
            for(float p:ribbon.vertices) check(Float.isFinite(p),"finite mesh after splash");
        }
        check(turns && folds,"3D rotation from spreading currents");
        check(sleeps,"quiet water stops updating the density field");
        double bottom=0;
        for(int i=0;i<water.count;i++) bottom+=water.y[i];
        check(bottom/water.count>335,"liquid settled at the bottom");
        water.wake();
        for(int i=0;i<240;i++) water.step(-2400,0);
        double side=0;
        for(int i=0;i<water.count;i++) {
            side+=water.x[i];
            check(water.x[i]>=0 && water.y[i]>=0 && water.x[i]<=360 && water.y[i]<=600,"fluid bounds");
        }
        check(side/water.count<155,"tilt moves the pool sideways");
        ribbon.project(0,3);
        check(ribbon.extentX==37 && ribbon.extentY==9,"flat readable mesh after restore");
        LetterRibbon quiet=new LetterRibbon(28,8,1,1);
        for(int i=0;i<1800;i++) quiet.ride(water,800,900,0,0,JellyWorld.STEP);
        check(quiet.roll==0 && quiet.yaw==0 && quiet.pitch==0,"no timer-driven rotation");
        System.out.println("Soft cards, shake, changing gravity, fluid and text mesh checks passed; liquid sleeps="+sleeps);
    }
    private static void bounds(JellyWorld.Body b) {
        float rx=b.radius(1,0),ry=b.radius(0,1);
        check(b.x>=rx-.01f && b.x<=360-rx+.01f && b.y>=ry-.01f && b.y<=600-ry+.01f,"finite in-bounds jelly");
    }
}
