package com.lcodexs.coursealarm;

/** Small two-sided text mesh. All measurements except the final vertices are in dp. */
final class LetterRibbon {
    final int cols, rows;
    final float[] vertices;
    final float halfW, halfH;
    private final float lift, offset;
    private final float[] current=new float[10];
    private float flex, rate, heading, wavePhase, wavePower;
    float roll,pitch,yaw;
    private float spin, tumble, tilt;
    float flowX,flowY;
    float extentX, extentY;

    LetterRibbon(float halfW, float halfH, float phase, float pace) {
        this.halfW=extentX=halfW;
        this.halfH=extentY=halfH;
        wavePhase=phase;
        lift=.68f*(float)Math.cos(phase)+.22f;
        offset=.82f*(float)Math.sin(phase+pace);
        cols=Math.max(6,Math.min(18,Math.round(halfW/3)));
        rows=Math.max(2,Math.min(8,Math.round(halfH/4)));
        vertices=new float[(cols+1)*(rows+1)*2];
    }

    private static float limit(float v,float max) { return Math.max(-max,Math.min(max,v)); }

    void ride(GlassFlow water,float x,float y,float vx,float vy,float dt) {
        float c=(float)Math.cos(roll),s=(float)Math.sin(roll);
        float w=Math.max(water.gap,.83f*halfW),h=Math.max(water.gap,.84f*halfH);
        if(!water.sample(x,y,current,0)) { current[0]=vx; current[1]=vy; }
        probe(water,x-w*c,y-w*s,2);
        probe(water,x+w*c,y+w*s,4);
        probe(water,x+h*s,y-h*c,6);
        probe(water,x-h*s,y+h*c,8);
        flowX=current[0]*.5f; flowY=current[1]*.5f;
        for(int i=2;i<10;i+=2) {
            flowX+=current[i]*.125f; flowY+=current[i+1]*.125f;
        }
        float alongX=current[4]-current[2],alongY=current[5]-current[3];
        float acrossX=current[8]-current[6],acrossY=current[9]-current[7];
        // Torque about the sheet centre, in the moving frame of its long and short axes.
        float curl=((alongY*c-alongX*s)*w-(acrossX*c+acrossY*s)*h)/(2*(w*w+h*h));
        float strain=(alongX*c+alongY*s)/(2*w), squeeze=(acrossY*c-acrossX*s)/(2*h);
        float slip=(flowY-vy)*c-(flowX-vx)*s, slipX=(flowX-vx)*c+(flowY-vy)*s;
        float wash=Math.abs(curl)+Math.abs(strain)+Math.abs(squeeze)+.022f*(Math.abs(slip)+Math.abs(slipX));
        float quiet=1/(1+wash*wash);
        float impulse=limit(8*curl+.047f*slip*offset,86);
        float pitchTorque=limit(.10f*slip*lift+5.4f*squeeze+1.6f*curl,78);
        float yawTorque=limit(.092f*slipX*offset-4.3f*strain+.9f*curl,72);
        // No upright target while there is a current. A faint righting moment in quiet
        // water lets a flipped label drift back to a readable angle rather than snap flat.
        spin+=dt*(impulse-(float)Math.sin(roll)*1.75f*quiet-spin*(2.1f+3.2f*(1-quiet)));
        tumble+=dt*(pitchTorque-5*quiet*(float)Math.sin(2*pitch)-2.6f*tumble);
        tilt+=dt*(yawTorque-5*quiet*(float)Math.sin(2*yaw)-2.8f*tilt);
        roll+=limit(spin,9)*dt;
        pitch+=limit(tumble,9)*dt;
        yaw+=limit(tilt,8)*dt;
        float desired=limit(slip*.014f+strain*.095f+curl*.12f,1);
        rate+=((desired-flex)*82-10*rate)*dt;
        flex+=rate*dt;
        heading+=(limit(slipX/22,1)-heading)*Math.min(1,dt*3);
        wavePower+=(Math.min(1.55f,.12f+wash*.24f)-wavePower)*Math.min(1,dt*5);
        wavePhase+=dt*(1.35f+wavePower*3.25f+Math.abs(spin)*.4f);
    }

    private void probe(GlassFlow water,float x,float y,int k) {
        if(water.sample(x,y,current,k)) return;
        current[k]=current[0]; current[k+1]=current[1];
    }

    void project(float strength,float dp) {
        // Identical ink on both faces. Retrace the shortest arc on restore.
        double ax=Math.IEEEremainder(pitch,Math.PI)*strength;
        double ay=Math.IEEEremainder(yaw,Math.PI)*strength;
        double az=Math.IEEEremainder(roll,2*Math.PI)*strength;
        float cp=(float)Math.cos(ax),sp=(float)Math.sin(ax);
        float cy=(float)Math.cos(ay),sy=(float)Math.sin(ay);
        float cr=(float)Math.cos(az),sr=(float)Math.sin(az);
        float amp=strength*Math.min(3.3f,halfW*.095f)*wavePower;
        float direction=heading+.55f*flex;
        float maxX=0,maxY=0;
        for(int i=0;i<=cols;i++) {
            float u=2f*i/cols-1;
            float lag=u*(1.65f*direction+.74f);
            float wave=(float)Math.sin(wavePhase+lag);
            float curl=(float)Math.cos(wavePhase+lag);
            float tail=1-.34f*u*heading;
            float bend=amp*tail*(wave+.42f*u*u*flex);
            float bow=amp*(1.7f*curl*tail+flex*u*u);
            float twist=strength*(.21f*wave*wavePower+.17f*flex*u);
            float ct=(float)Math.cos(twist),st=(float)Math.sin(twist);
            for(int j=0;j<=rows;j++) {
                float h=halfH*(2f*j/rows-1);
                float y=h*ct+bend,z=bow+h*st;
                float ry=y*cp-z*sp,rz=z*cp+y*sp;
                float rx=u*halfW*cy+rz*sy;
                float perspective=260/(260-(rz*cy-u*halfW*sy));
                float px=(rx*cr-ry*sr)*perspective,py=(rx*sr+ry*cr)*perspective;
                int k=2*(j*(cols+1)+i);
                vertices[k]=px*dp;
                vertices[k+1]=py*dp;
                maxX=Math.max(maxX,Math.abs(px));
                maxY=Math.max(maxY,Math.abs(py));
            }
        }
        extentX=maxX; extentY=maxY;
    }
}
