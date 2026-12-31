package com.example.linetracker;

import java.util.List;

/** Causal selection: strong new observation, or weaker observed point on the existing path. */
final class FrameBallSelector {
    private BallTrackletSelector.Observation last, older;
    void reset() { last=null;older=null; }
    BallTrackletSelector.Observation select(List<BallTrackletSelector.Observation> candidates,long now,boolean blocked,boolean cut) {
        if(cut || blocked || (last!=null && (now<=last.time || now-last.time>200))) reset();
        if(blocked || cut || candidates.isEmpty()) return null;
        BallTrackletSelector.Observation best=null, near=null;
        double nearQuality=-Double.MAX_VALUE;
        double px=0,py=0, gate=0;
        if(last!=null) {
            long dt=now-last.time;
            px=last.x;py=last.y;
            if(older!=null && last.time>older.time) {
                px+=(last.x-older.x)*(double)dt/(last.time-older.time);
                py+=(last.y-older.y)*(double)dt/(last.time-older.time);
            }
            gate=12+Math.min(15,dt*.035);
        }
        for(BallTrackletSelector.Observation c:candidates) {
            if(c.time!=now || !Double.isFinite(c.score)) continue;
            if(best==null || c.score>best.score) best=c;
            if(last!=null && c.score>=.20) {
                double d=Math.hypot(c.x-px,c.y-py), q=c.score-.004*d;
                boolean accelerating=false;
                if(older!=null && last.time>older.time && c.score>=.23) {
                    long dt=now-last.time;
                    double expectedY=py-last.y, actualY=c.y-last.y;
                    // A baseball rendered in perspective can increase its screen speed rapidly.
                    accelerating=dt<=75 && expectedY>=3 && actualY>=Math.max(2,.25*expectedY)
                        && actualY<=Math.min(3.5*dt,3.5*expectedY+10)
                        && Math.abs(c.x-px)<=14;
                    if(accelerating)q=c.score-.004*Math.hypot(c.x-px,Math.max(0,Math.abs(c.y-py)-18));
                }
                if((d<=gate || accelerating) && q>nearQuality) {near=c;nearQuality=q;}
            }
        }
        if(best==null) return null;
        boolean matched=near!=null && (best.score<.72 || near.score+.12>=best.score);
        if(matched) best=near;
        if(best.score<(matched?.20:.45)) return null;
        if(!matched && (best.x<8 || best.x>144 || best.y<20)) return null;
        older=last;last=best;
        return best;
    }
}
