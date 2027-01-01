package com.example.linetracker;


/** Reads a newly appearing, filled color mark inside the confirmed game zone.
 * Input is the unannotated OpenCV HSV ROI (H 0..179). The existing HUD uses
 * thin outlines; filled-area and change tests help reject those outlines.
 */
public final class GameGuessHitDetector {
    private static final int W=152, H=275, N=W*H;
    private static final int YELLOW=1, GREEN=2;
    private static final long HOLD_MS=75, CLEAR_MS=100, MAX_MARK_MS=450;
    private final float[] background=new float[N*3];
    private final byte[] mask=new byte[N], support=new byte[N];
    private final int[] queue=new int[N];
    private boolean ready;
    private int left,top,right,bottom,warmup;
    private int active;
    private long first=-1,last=-1;

    public static final class Reading {
        public final PitchForecastModel.Call call;
        public final long firstMs, lastMs;
        private Reading(int color,long first,long last) {
            call=color==YELLOW?PitchForecastModel.Call.STRIKE:PitchForecastModel.Call.BALL;
            firstMs=first;lastMs=last;
        }
        public boolean valid(long now) {
            return now>=lastMs && now-firstMs<=MAX_MARK_MS && now-lastMs<=HOLD_MS;
        }
        public boolean matches(PitchForecastModel.Forecast f) {
            // A mark from a previous pitch must not override this pitch.
            return f!=null && firstMs>=f.firstMs-80 && firstMs<=f.crossingMs-8;
        }
    }

    public void reset() {
        ready=false;warmup=0;active=0;first=last=-1;
    }

    private void initialize(byte[] hsv, GameStrikeZoneDetector.Zone z) {
        for(int i=0;i<N*3;i++) background[i]=hsv[i]&255;
        left=z.left;top=z.top;right=z.right;bottom=z.bottom;
        ready=true;warmup=1;active=0;first=last=-1;
    }

    private static int color(int h,int s,int v) {
        if(s<125 || v<125) return 0;
        if(h>=18 && h<=38) return YELLOW;
        if(h>=40 && h<=88) return GREEN;
        return 0;
    }

    private void adapt(byte[] hsv,int x0,int y0,int x1,int y1) {
        for(int y=y0;y<y1;y++)for(int x=x0;x<x1;x++) {
            int p=3*(y*W+x);
            for(int c=0;c<3;c++) background[p+c]+=.12f*((hsv[p+c]&255)-background[p+c]);
        }
    }

    public void update(byte[] hsv,GameStrikeZoneDetector.Zone z,long now) {
        if(hsv==null || hsv.length<N*3 || z==null || z.left<0 || z.top<0 ||
            z.right>=W || z.bottom>=H || z.right-z.left<12 || z.bottom-z.top<12) {
            reset();return;
        }
        if(!ready || Math.abs(left-z.left)>3 || Math.abs(right-z.right)>3 ||
            Math.abs(top-z.top)>3 || Math.abs(bottom-z.bottom)>3 || (last>=0 && now<last)) {
            initialize(hsv,z);return;
        }
        left=z.left;top=z.top;right=z.right;bottom=z.bottom;
        // Ignore the border, where the application's own guide is drawn.
        int x0=left+3,x1=right-2,y0=top+3,y1=bottom-2;
        if(warmup<3) {adapt(hsv,x0,y0,x1,y1);warmup++;return;}
        for(int y=y0;y<y1;y++)for(int x=x0;x<x1;x++) {
            int i=y*W+x,p=3*i,h=hsv[p]&255,s=hsv[p+1]&255,v=hsv[p+2]&255;
            int c=color(h,s,v);
            boolean changed=Math.abs(h-background[p])>=7 ||
                s-background[p+1]>=35 || v-background[p+2]>=42;
            mask[i]=(byte)(changed?c:0);
        }
        System.arraycopy(mask,0,support,0,N);
        int yellow=0,green=0;
        // Connected components reject thin circles, guide lines and large field changes.
        for(int y=y0;y<y1;y++)for(int x=x0;x<x1;x++) {
            int start=y*W+x,c=mask[start];
            if(c==0)continue;
            int head=0,tail=0,minX=x,maxX=x,minY=y,maxY=y,core=0;
            queue[tail++]=start;mask[start]=0;
            while(head<tail) {
                int p=queue[head++],px=p%W,py=p/W;
                minX=Math.min(minX,px);maxX=Math.max(maxX,px);
                minY=Math.min(minY,py);maxY=Math.max(maxY,py);
                // Count four-neighbor support in the original color image below.
                if(px>x0 && px<x1-1 && py>y0 && py<y1-1) {
                    if(support[p-1]==c && support[p+1]==c &&
                       support[p-W]==c && support[p+W]==c) core++;
                }
                if(px>x0 && mask[p-1]==c){mask[p-1]=0;queue[tail++]=p-1;}
                if(px<x1-1 && mask[p+1]==c){mask[p+1]=0;queue[tail++]=p+1;}
                if(py>y0 && mask[p-W]==c){mask[p-W]=0;queue[tail++]=p-W;}
                if(py<y1-1 && mask[p+W]==c){mask[p+W]=0;queue[tail++]=p+W;}
            }
            int bw=maxX-minX+1,bh=maxY-minY+1,area=tail;
            if(area<14 || bw<4 || bh<4 || area>(x1-x0)*(y1-y0)*.60 ||
                area<.45*bw*bh || core<Math.max(4,area*.22))continue;
            int strength=area+core;
            if(c==YELLOW)yellow=Math.max(yellow,strength);
            else green=Math.max(green,strength);
        }
        int found=yellow>0 && yellow>=green*1.35?YELLOW:
            green>0 && green>=yellow*1.35?GREEN:0;
        if(found!=0) {
            if(active!=found) {active=found;first=now;}
            last=now;
            // Keep the pre-mark background until the mark disappears.
            return;
        }
        if(active!=0 && now-last<CLEAR_MS)return;
        if(active!=0) {active=0;first=last=-1;}
        adapt(hsv,x0,y0,x1,y1);
    }

    public Reading reading(long now) {
        if(active==0 || now<last || now-first>MAX_MARK_MS || now-last>HOLD_MS)return null;
        return new Reading(active,first,last);
    }
}
