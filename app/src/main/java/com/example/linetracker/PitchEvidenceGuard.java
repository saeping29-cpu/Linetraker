package com.example.linetracker;

/** Refuses to turn a low-quality moving blob into a swing solely because
 * the ETA regressor has a pattern match. Not a second ball detector. */
public final class PitchEvidenceGuard {
    private PitchEvidenceGuard(){}
    public static boolean allows(TemporalBallTracker.Track track,int level){
        if(track==null||track.samples.size()<2)return false;
        var l=track.samples;int n=l.size();
        double score=0,motion=0,lo=Double.POSITIVE_INFINITY,hi=0;
        int strong=0,shapes=0;TemporalBallTracker.Sample firstShape=null,lastShape=null;
        for(var s:l){
            score+=s.point.score;motion+=s.motion;
            if(s.point.score>=.67&&s.motion>=.35)strong++;
            if(Double.isFinite(s.diameter)&&s.diameter>=2.0&&s.diameter<=20){
                shapes++;lo=Math.min(lo,s.diameter);hi=Math.max(hi,s.diameter);
                if(firstShape==null)firstShape=s;lastShape=s;
            }
        }
        double mean=score/n,mm=motion/n;
        if(level<=0)return true;
        // Strong detector evidence does not need a visible circular outline;
        // motion blur or a tiny release image may hide the width estimate.
        if(mean>=(level==1?.72:.76)&&strong>=2&&mm>=.40)return true;
        if(shapes>=2 && mean>=.50&&mm>=.42&&hi/lo<=3.2){
            double travel=lastShape.point.y-firstShape.point.y;
            // A measured minor axis that shrinks sharply as the ball approaches
            // is inconsistent. A constant/uncertain width is not alone decisive.
            if(travel>=4&&lastShape.diameter>=firstShape.diameter*.70)return true;
        }
        return level==1&&n>=3&&strong>=2&&mean>=.64&&mm>=.48&&shapes>=1;
    }
    public static PitchForecastModel.Forecast apply(PitchForecastModel.Forecast f,TemporalBallTracker.Track track,int level){
        if(f==null||f.crossed||f.call!=PitchForecastModel.Call.STRIKE)return f;
        return allows(track,level)?f:f.withCall(PitchForecastModel.Call.UNCERTAIN);
    }
}
