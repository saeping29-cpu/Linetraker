package com.example.linetracker;

import java.util.Arrays;

/** Finds the game's neutral, bright four-sided strike-zone outline in the ROI.
 * The app's yellow guide is deliberately excluded by the saturation weighting.
 * All coordinates are in the 152 x 275 detector grid.
 */
public final class GameStrikeZoneDetector {
    private static final int W=152,H=275,N=W*H;
    private static final long INTERVAL_MS=300, EXPIRE_MS=8000;
    private static final int PEAKS=7, CONFIRM=3;
    private final float[] v=new float[N],h=new float[N];
    private final float[] vp=new float[(H+1)*W],hp=new float[H*(W+1)];
    private final float[] xStrength=new float[W],yStrength=new float[H];
    private final int[] lefts=new int[PEAKS],rights=new int[PEAKS],tops=new int[PEAKS],bottoms=new int[PEAKS];
    private long lastCheck=-1,lastGood=-1;
    private Zone locked,pending;
    private int confirmations;
    private boolean suspended;

    public static final class Zone {
        public final int left,top,right,bottom;
        public final float quality;
        Zone(int left,int top,int right,int bottom,float quality) {
            this.left=left;this.top=top;this.right=right;this.bottom=bottom;this.quality=quality;
        }
    }
    private static float clamp(float x,float lo,float hi){return Math.max(lo,Math.min(hi,x));}
    private static float ridge(float vc,float vl,float vr,float sc,float sl,float sr) {
        float dv=vc-(vl+vr)*.5f,ds=(sl+sr)*.5f-sc;
        return clamp(dv-5,0,50)*clamp((170-sc)/120,0,1)
            +.30f*clamp(ds-5,0,45)*clamp(dv/15,0,1);
    }
    private static float sat(byte[] hsv,int at){return hsv[3*at+1]&255;}
    private static float val(byte[] hsv,int at){return hsv[3*at+2]&255;}
    private float vertical(int x,int a,int b){return (vp[b*W+x]-vp[a*W+x])/(b-a);}
    private float horizontal(int y,int a,int b){int p=y*(W+1);return (hp[p+b]-hp[p+a])/(b-a);}
    private static void peaks(float[] strength,int lo,int hi,int[] out) {
        Arrays.fill(out,-1);
        for(int k=0;k<out.length;k++) {
            int best=-1;
            for(int i=lo;i<hi;i++) {
                boolean close=false;
                for(int j=0;j<k;j++)if(Math.abs(out[j]-i)<3){close=true;break;}
                if(!close && (best<0 || strength[i]>strength[best]))best=i;
            }
            out[k]=best;
        }
    }
    /** Returns null when any side lacks support. No ball or game state is inferred. */
    Zone find(byte[] hsv) {
        if(hsv==null || hsv.length<3*N)return null;
        Arrays.fill(v,0);Arrays.fill(h,0);
        for(int y=2;y<H-2;y++)for(int x=2;x<W-2;x++) {
            int p=y*W+x;
            float vc=val(hsv,p),sc=sat(hsv,p);
            v[p]=ridge(vc,val(hsv,p-2),val(hsv,p+2),sc,sat(hsv,p-2),sat(hsv,p+2));
            h[p]=ridge(vc,val(hsv,p-2*W),val(hsv,p+2*W),sc,sat(hsv,p-2*W),sat(hsv,p+2*W));
        }
        Arrays.fill(vp,0);
        for(int y=0;y<H;y++) {
            int row=y*W,pre=(y+1)*W;
            for(int x=0;x<W;x++)vp[pre+x]=vp[row+x]+v[row+x];
            int hr=y*(W+1);hp[hr]=0;
            for(int x=0;x<W;x++)hp[hr+x+1]=hp[hr+x]+h[row+x];
        }
        for(int x=0;x<W;x++)xStrength[x]=vertical(x,120,195);
        for(int y=0;y<H;y++)yStrength[y]=horizontal(y,45,107);
        peaks(xStrength,8,69,lefts);peaks(xStrength,84,145,rights);
        peaks(yStrength,55,140,tops);peaks(yStrength,165,255,bottoms);
        Zone best=null;
        for(int l:lefts)for(int r:rights) {
            if(l<0||r<0||r-l<45||r-l>125||Math.abs((l+r)*.5f-76)>23)continue;
            for(int t:tops)for(int b:bottoms) {
                if(t<0||b<0||b-t<65||b-t>175)continue;
                float a=vertical(l,t+3,b-2),c=vertical(r,t+3,b-2);
                float d=horizontal(t,l+3,r-2),e=horizontal(b,l+3,r-2);
                float min=Math.min(Math.min(a,c),Math.min(d,e));
                float quality=(a+c+d+e)*.25f+.5f*min-.06f*Math.abs((l+r)*.5f-76);
                if(min<17 || quality<45)continue;
                if(best==null || quality>best.quality)best=new Zone(l,t,r,b,quality);
            }
        }
        return best;
    }
    private static boolean near(Zone a,Zone b,int tolerance) {
        return a!=null && b!=null && Math.abs(a.left-b.left)<=tolerance &&
            Math.abs(a.top-b.top)<=tolerance && Math.abs(a.right-b.right)<=tolerance &&
            Math.abs(a.bottom-b.bottom)<=tolerance;
    }
    private static int blend(int a,int b){return Math.round(a*.75f+b*.25f);}
    public void update(byte[] hsv,long now) {
        if(lastCheck>=0 && now>=lastCheck && now-lastCheck<INTERVAL_MS)return;
        if(lastCheck>=0 && now<lastCheck)reset();
        lastCheck=now;
        if(lastGood>=0 && now-lastGood>EXPIRE_MS) {
            locked=null;pending=null;confirmations=0;suspended=false;lastGood=-1;
        }
        Zone found=find(hsv);
        if(found==null) {
            if(locked==null){pending=null;confirmations=0;}
            return; // the outline can fade during a pitch
        }
        if(near(locked,found,10)) {
            locked=new Zone(blend(locked.left,found.left),blend(locked.top,found.top),
                blend(locked.right,found.right),blend(locked.bottom,found.bottom),found.quality);
            lastGood=now;suspended=false;pending=null;confirmations=0;
            return;
        }
        if(locked!=null)suspended=true;
        if(near(pending,found,7))confirmations++;
        else {pending=found;confirmations=1;}
        if(confirmations>=CONFIRM) {
            locked=found;lastGood=now;suspended=false;pending=null;confirmations=0;
        }
    }
    public Zone current(long now) {
        return !suspended && locked!=null && now>=lastGood && now-lastGood<=EXPIRE_MS?locked:null;
    }
    public void reset() {lastCheck=lastGood=-1;locked=pending=null;confirmations=0;suspended=false;}
}
