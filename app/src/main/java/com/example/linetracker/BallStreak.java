package com.example.linetracker;

/** Local bright component geometry, measured only around a previously accepted ball.
 * Deliberately does not change the detector's reported center or candidate selection. */
public final class BallStreak {
    private static final int R=22,S=2*R+1;
    private final boolean[] seen=new boolean[S*S];
    private final int[] queue=new int[S*S];
    public static final class Shape {
        public final double length,width,axisX,axisY,diameter;
        Shape(double l,double w,double x,double y){this(l,w,x,y,w);}
        Shape(double l,double w,double x,double y,double diameter){
            length=l;width=w;axisX=x;axisY=y;this.diameter=diameter;
        }
        public boolean usableDiameter() {
            // Minor axis is less affected by motion smear than the long axis.
            return Double.isFinite(diameter)&&diameter>=2.5&&diameter<=20&&Double.isFinite(width)&&Double.isFinite(length)&&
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
        double ax=Math.cos(angle),ay=Math.sin(angle);
        // Measure the half-maximum width across the streak at three nearby
        // locations. Reject profiles that disagree or touch the patch edge.
        double diameter=profileDiameter(gray,w,h,cx+x,cy+y,ax,ay,bg);
        return new Shape(4*Math.sqrt(a),4*Math.sqrt(b),ax,ay,diameter);
    }
    private static double sample(float[] g,int w,int h,double x,double y){
        int ix=(int)Math.floor(x),iy=(int)Math.floor(y);
        if(ix<0||iy<0||ix>=w-1||iy>=h-1)return Double.NaN;
        double fx=x-ix,fy=y-iy;
        return (1-fy)*((1-fx)*g[iy*w+ix]+fx*g[iy*w+ix+1])+
            fy*((1-fx)*g[(iy+1)*w+ix]+fx*g[(iy+1)*w+ix+1]);
    }
    private static double profileDiameter(float[] g,int w,int h,double x,double y,
            double ax,double ay,double bg){
        double[] widths=new double[3];
        for(int j=-1;j<=1;j++){
            double px=x+j*ax,py=y+j*ay,peak=sample(g,w,h,px,py);
            if(!Double.isFinite(peak)||peak-bg<25)return Double.NaN;
            double threshold=bg+(peak-bg)*.5,diameter=0;
            for(int sign=-1;sign<=1;sign+=2){
                double prev=peak;boolean found=false;
                for(int step=1;step<=12;step++){
                    double z=sample(g,w,h,px-sign*ay*step,py+sign*ax*step);
                    if(!Double.isFinite(z))return Double.NaN;
                    if(z<=threshold){
                        diameter+=step-1+(prev-threshold)/Math.max(1e-6,prev-z);
                        found=true;break;
                    }
                    prev=z;
                }
                if(!found)return Double.NaN;
            }
            widths[j+1]=diameter;
        }
        java.util.Arrays.sort(widths);
        return widths[0]>=2 && widths[2]<=widths[0]*1.4 ? widths[1] : Double.NaN;
    }

}
