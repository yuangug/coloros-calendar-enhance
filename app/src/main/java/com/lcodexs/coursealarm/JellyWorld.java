package com.lcodexs.coursealarm;

/** Fixed-step, screen-sized soft boxes. Distances are dp; angular velocities are rad/s. */
final class JellyWorld {
    static final float STEP = 1f/120;
    private static final float FRICTION = .35f, BOUNCE = .65f;
    final Body[] bodies;
    private final float width, height;
    private float elapsed, quiet;
    private float nx, ny, depth;

    static final class Body {
        final float inverseMass, inverseMoment, halfW, halfH, delay;
        float x,y,vx,vy,angle,spin, sx=1,sy=1, shear;
        float light, lightX, lightY;
        private float ax,ay,aw,ah, strain, strainSpeed, shearSpeed, load;
        private float restX,restY,restAngle,restStrain,hitCooldown;
        private float c=1,s,rx,ry;

        Body(CourseShape card, int i, float width, float height) {
            x=card.x(); y=card.y();
            // A very tall course can extend beyond both edges of the visible grid.
            float fit=Math.min(1,Math.min(width/card.width(),height/card.height())*.98f);
            halfW=card.width()*fit*.5f; halfH=card.height()*fit*.5f;
            inverseMass=1/(halfW*halfH);
            inverseMoment=3*inverseMass/(halfW*halfW+halfH*halfH);
            delay=.11f+((i*37)%97)*.0011f;
            spin=(i%2==0 ? 1 : -1)*(.035f + (i%5)*.035f);
        }

        void integrate(float elapsed, float gx, float gy) {
            float speed = Math.min(1, (vx*vx+vy*vy)/360000);
            float falling = (vy*c-vx*s);
            float stretch = (.5f-falling*falling/(vx*vx+vy*vy+1))*.245f*speed;
            hitCooldown-=STEP;
            strainSpeed += ((stretch+load-strain)*690-11.8f*strainSpeed)*STEP;
            strain=clamp(strain + STEP*strainSpeed,-.30f,.30f);
            if(Math.abs(strain)>=.30f) strainSpeed*=-.28f;
            shearSpeed+=(-520*shear-12*shearSpeed)*STEP;
            shear=clamp(shear+shearSpeed*STEP,-.095f,.095f);
            float pulse = elapsed < delay ? .083f*(float)Math.sin(Math.PI*elapsed/delay) : 0;
            sx=clamp(1+pulse+strain,.7f,1.25f);
            sy=clamp(1+pulse-strain,.7f,1.25f);
            load=0;
            light *= .90f;
            if (elapsed >= delay) {
                vx=clamp((vx+gx*STEP)*.9985f,-1250,1250);
                vy=clamp((vy+gy*STEP)*.9985f,-1250,1250);
                spin=clamp(spin*.993f,-9,9);
                x+=vx*STEP; y+=vy*STEP;
                angle+=spin*STEP;
            }
            c=(float)Math.cos(angle); s=(float)Math.sin(angle);
            aw=halfW*sx; ah=halfH*sy;
            rx=Math.abs(c)*aw+Math.abs(s)*ah;
            ry=Math.abs(s)*aw+Math.abs(c)*ah;
        }

        void fit(float width,float height) {
            float scale=Math.min(1,Math.min(width/(2*rx),height/(2*ry)));
            if(scale<1) { sx*=scale; sy*=scale; aw*=scale; ah*=scale; rx*=scale; ry*=scale; }
        }

        float radius(float dx,float dy) {
            return Math.abs(dx*c+dy*s)*aw+Math.abs(dy*c-dx*s)*ah;
        }

        // Midpoint for a flat face, opposing corner for a glancing hit.
        float supportTangent(float dx,float dy) {
            float u=dx*c+dy*s, v=dy*c-dx*s;
            return -v*aw*clamp(aw*u/1.8f,-1,1)+u*ah*clamp(ah*v/1.8f,-1,1);
        }

        void squash(float dx,float dy,float hit,float lever) {
            float u=dx*c+dy*s, v=dy*c-dx*s;
            float side=v*v-u*u;
            if (hit>48 && hitCooldown<=0) {
                // One elastic pulse per impact, never six pulses from the solver iterations.
                float impulse=Math.min(11.5f,hit*.045f);
                strainSpeed=clamp(strainSpeed+side*impulse,-12,12);
                shearSpeed+=clamp(lever/Math.max(halfW,halfH)+u*v,-1,1)*impulse*.42f;
                hitCooldown=.095f;
                light = Math.min(1,hit/380);
                lightX=u; lightY=v;
            }
            load = clamp(load+side*hit*.0013f,-.085f,.085f);
        }
    }

    JellyWorld(float width,float height,CourseShape[] cards) {
        this.width=width; this.height=height;
        bodies=new Body[cards.length];
        for (int i=0;i<bodies.length;i++) bodies[i]=new Body(cards[i],i,width,height);
    }

    private static float clamp(float n,float min,float max) { return Math.max(min,Math.min(max,n)); }

    void wake() { quiet=0; }

    boolean step(float gx,float gy) {
        elapsed+=STEP;
        for (Body a:bodies) { a.integrate(elapsed,gx,gy); a.fit(width,height); }
        for (int pass=0;pass<6;pass++) {
            for (int i=0;i<bodies.length;i++) {
                Body a=bodies[i];
                for(int j=i+1;j<bodies.length;j++) {
                    Body b=bodies[j];
                    float dx=b.x-a.x,dy=b.y-a.y;
                    if (Math.abs(dx)>=a.rx+b.rx || Math.abs(dy)>=a.ry+b.ry) continue;
                    depth=Float.MAX_VALUE;
                    if (overlap(a,b,dx,dy,a.c,a.s) && overlap(a,b,dx,dy,-a.s,a.c)
                        && overlap(a,b,dx,dy,b.c,b.s) && overlap(a,b,dx,dy,-b.s,b.c))
                        collide(a,b,nx,ny,depth);
                }
                if (a.x < a.rx) collide(a,null,-1,0,a.rx-a.x);
                if (a.x > width-a.rx) collide(a,null,1,0,a.x+a.rx-width);
                if (a.y < a.ry) collide(a,null,0,-1,a.ry-a.y);
                if (a.y > height-a.ry) collide(a,null,0,1,a.y+a.ry-height);
            }
        }
        // Contact corrections can alternate sign while the stack stays put. Measure the
        // actual movement of corners over a short window instead of instantaneous velocity.
        quiet+=STEP;
        if(quiet<.35f) return false;
        quiet=0;
        boolean still=elapsed>1.3f;
        for(Body b:bodies) {
            float move=Math.abs(b.x-b.restX)+Math.abs(b.y-b.restY)+
                    Math.max(b.halfH,b.halfW)*(Math.abs(b.angle-b.restAngle)+Math.abs(b.strain-b.restStrain));
            still &= move<1.75f && b.light<.05f;
            b.restX=b.x; b.restY=b.y; b.restAngle=b.angle; b.restStrain=b.strain;
        }
        return still;
    }

    private boolean overlap(Body a,Body b,float dx,float dy,float u,float v) {
        float d=dx*u+dy*v;
        float penetration=a.radius(u,v)+b.radius(u,v)-Math.abs(d);
        if(penetration<=0) return false;
        if(penetration<depth) {
            depth=penetration; nx=d>=0?u:-u; ny=d>=0?v:-v;
        }
        return true;
    }

    private void collide(Body a,Body b,float dx,float dy,float penetration) {
        float im=a.inverseMass+(b==null?0:b.inverseMass);
        float correction=b==null?penetration:Math.max(0,penetration-.04f)*.72f*a.inverseMass/im;
        a.x-=correction*dx; a.y-=correction*dy;
        float ra=a.radius(dx,dy), rb=0, ta=a.supportTangent(dx,dy), tb=0;
        if (b!=null) {
            float shift=correction*b.inverseMass/a.inverseMass;
            b.x+=shift*dx; b.y+=shift*dy;
            rb=b.radius(dx,dy);
            float separation=(b.y-a.y)*dx-(b.x-a.x)*dy;
            float limitA=a.radius(-dy,dx), limitB=b.radius(-dy,dx);
            float faceB=b.supportTangent(dx,dy);
            ta=clamp((ta+separation-faceB)*.5f,Math.max(-limitA,separation-limitB),Math.min(limitA,separation+limitB));
            tb=ta-separation;
        }
        float closing=a.vx*dx+a.vy*dy-a.spin*ta;
        if(b!=null) closing-=b.vx*dx+b.vy*dy-b.spin*tb;
        if(closing<=0) return;
        float normal=closing*(closing>55 ? 1+BOUNCE : 1)/
                (im+ta*ta*a.inverseMoment+(b==null?0:tb*tb*b.inverseMoment));
        float sliding=a.vy*dx-a.vx*dy+a.spin*ra;
        if(b!=null) sliding-=b.vy*dx-b.vx*dy-b.spin*rb;
        float friction=clamp(sliding/(im+ra*ra*a.inverseMoment+(b==null?0:rb*rb*b.inverseMoment)),
                -normal*FRICTION,normal*FRICTION);
        float ix=normal*dx-friction*dy, iy=normal*dy+friction*dx;
        a.vx-=ix*a.inverseMass; a.vy-=iy*a.inverseMass;
        a.spin=(a.spin+(ta*normal-ra*friction)*a.inverseMoment)*.976f;
        a.squash(dx,dy,normal*a.inverseMass,ta);
        if(b!=null) {
            b.vx+=ix*b.inverseMass; b.vy+=iy*b.inverseMass;
            b.spin=(b.spin-(tb*normal+rb*friction)*b.inverseMoment)*.976f;
            b.squash(-dx,-dy,normal*b.inverseMass,-tb);
        }
    }
}
