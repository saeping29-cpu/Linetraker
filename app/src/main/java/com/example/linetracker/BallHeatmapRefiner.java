package com.example.linetracker;

/** Local 3x3 score map around a measured candidate. Coordinates remain in the current image. */
public final class BallHeatmapRefiner {
    private BallHeatmapRefiner() {}
    public static final class Center {
        public final float x,y;
        Center(float x,float y){this.x=x;this.y=y;}
    }
    /** Row-major scores, center at index 4. Bound shifts to avoid moving to a nearby object. */
    public static Center center(int x,int y,double[] scores) {
        if(scores==null || scores.length!=9 || !Double.isFinite(scores[4]))
            return new Center(x,y);
        double peak=scores[4];
        for(double s:scores) if(!Double.isFinite(s) || s>peak+.12)return new Center(x,y);
        double sw=0,dx=0,dy=0;
        for(int i=0;i<9;i++){
            // Suppress flat background and emphasize the local peak.
            double weight=Math.exp((scores[i]-peak)/.10);
            int ox=i%3-1,oy=i/3-1;
            sw+=weight;dx+=weight*ox;dy+=weight*oy;
        }
        if(sw<=0)return new Center(x,y);
        return new Center(x+(float)Math.max(-.75,Math.min(.75,dx/sw)),
                          y+(float)Math.max(-.75,Math.min(.75,dy/sw)));
    }
}
