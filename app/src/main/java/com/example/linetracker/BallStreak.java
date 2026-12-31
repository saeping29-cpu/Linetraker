package com.example.linetracker;

/** Local bright component geometry, measured only around a previously accepted ball.
 * Deliberately does not change the detector's reported center or candidate selection. */
public final class BallStreak {
    private static final int R=22,S=2*R+1;
    private final boolean[] seen=new boolean[S*S];
    private final int[] queue=new int[S*S];
    public static final class Shape {
        public final double length,width,axisX,axisY;
        Shape(double l,double w,double x,double y){length=l;width=w;axisX=x;axisY=y;}
        public boolean usableDiameter() {
            // Minor axis is less affected by motion smear than the long axis.
            return Double.isFinite(width)&&Double.isFinite(length)&&width>=2.5&&width<=20&&
                length>=width&&length<=width*4;
        }
        public boolean agrees(double dx,double dy) {
            double d=Math.hypot(dx,dy);
            return d>=2 && length>=width*1.65 && length>=6 &&
                Math.abs(dx*axisX+dy*axisY)/d>=.90;
        }
    }
    public Shape measure(float[] gray,int w,int h,int cx,int cy) {
        if(gray==null || gray.length<(long)w*h || cx<R || cy<R || cx>=w-R || cy>=h-R)return null;
        float peak=gray[cy*w+cx];
        if(!Float.isFinite(peak)||peak<165)return null;
        float bg=0;
        for(int k=-R;k<=R;k+=4)bg+=gray[(cy-R)*w+cx+k]+gray[(cy+R)*w+cx+k]+gray[(cy+k)*w+cx-R]+gray[(cy+k)*w+cx+R];
        bg/=48;
        float threshold=Math.max(155,bg+.55f*(peak-bg));
        if(peak-threshold<10)return null;
        java.util.Arrays.fill(seen,false);
        int head=0,tail=0;queue[tail++]=R*S+R;seen[R*S+R]=true;
        double x=0,y=0,xx=0,xy=0,yy=0;boolean clipped=false;
        while(head<tail){
            int p=queue[head++],u=p%S-R,v=p/S-R;
            x+=u;y+=v;xx+=u*u;xy+=u*v;yy+=v*v;
            if(Math.abs(u)==R||Math.abs(v)==R)clipped=true;
            for(int dy=-1;dy<=1;dy++)for(int dx=-1;dx<=1;dx++){
                int a=u+dx,b=v+dy;
                if(Math.abs(a)>R||Math.abs(b)>R)continue;
                int j=(b+R)*S+a+R;
                if(!seen[j]){seen[j]=true;if(gray[(cy+b)*w+cx+a]>=threshold)queue[tail++]=j;}
            }
        }
        if(clipped||tail<7||tail>420)return null;
        x/=tail;y/=tail;if(Math.hypot(x,y)>10)return null;
        xx=xx/tail-x*x;xy=xy/tail-x*y;yy=yy/tail-y*y;
        double d=Math.hypot(xx-yy,2*xy),a=Math.max(0,(xx+yy+d)/2),b=Math.max(0,(xx+yy-d)/2);
        double angle=.5*Math.atan2(2*xy,xx-yy);
        return new Shape(4*Math.sqrt(a),4*Math.sqrt(b),Math.cos(angle),Math.sin(angle));
    }
}
