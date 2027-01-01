package com.example.linetracker;

/** Production fusion. The original forecast is retained for steady trajectories;
 * the adaptive bank fills accelerating trajectories. Conflicting ball evidence
 * blocks a swing rather than averaging opposite calls. */
public final class AdaptiveTimingEngine {
    private final AdaptiveFlightModel bank=new AdaptiveFlightModel();
    private final PitchForecastModel legacy=new PitchForecastModel();
    private long active=-1;
    public void resetPitch(){active=-1;legacy.reset();bank.resetPitch();}
    public int trainingExamples(){return bank.trainingExamples();}
    public PitchForecastModel.Forecast forecast(TemporalBallTracker.Track track,double left,double right,double top,double target) {
        if(track==null)return null;
        if(track.id!=active){active=track.id;legacy.reset();}
        var points=track.points();
        var a=points.get(points.size()-2);var b=points.get(points.size()-1);
        // Calling bank also records the actual observed crossing for later pitches.
        var multi=bank.forecast(track,left,right,top,target);
        if(b.y>=target){
            double ratio=(b.y>a.y&&a.y<target)?(target-a.y)/(b.y-a.y):1;
            double x=a.x+ratio*(b.x-a.x);
            long crossing=a.time+Math.round(ratio*(b.time-a.time));
            var call=x>=left&&x<=right?PitchForecastModel.Call.STRIKE:PitchForecastModel.Call.BALL;
            return new PitchForecastModel.Forecast(track.id,points.get(0).time,b.time,crossing,
                target,x,8,crossing-b.time,3,(b.y-a.y)/(double)Math.max(1,b.time-a.time),0,points.size(),call,true,x>=left&&x<=right);
        }
        var early=EarlyArrivalModel.estimate(track.id,points,left,right,top,target,null);
        PitchForecastModel.Forecast conventional=null;
        if(points.size()>=3){
            for(var p:points)if(p.time>legacy.latestObservedMs())
                conventional=legacy.observe(p.time,p.x,p.y,p.score,left,right,target);
            if(conventional==null)conventional=legacy.earlyFallback(b.time,left,right,target);
        }
        var classic=EarlyArrivalModel.select(early,conventional,track.id,points);
        if(classic!=null&&classic.crossed)return classic;
        double velocity=(b.y-a.y)/(double)Math.max(1,b.time-a.time);
        boolean steady=false;
        if(points.size()>=3){
            var c=points.get(points.size()-3);
            double previous=(a.y-c.y)/(double)Math.max(1,a.time-c.time);
            steady=previous>.20&&velocity>.20&&Math.abs(velocity-previous)<=Math.max(.075,.19*Math.max(velocity,previous));
        }
        if(steady&&classic!=null&&conventional!=null&&conventional.residual<=3&&
                conventional.call==PitchForecastModel.Call.STRIKE && multi!=null&&multi.call!=PitchForecastModel.Call.BALL)
            return conventional.withPitchId(track.id);
        if(multi==null)return classic;
        if(classic!=null&&classic.call==PitchForecastModel.Call.BALL&&multi.call==PitchForecastModel.Call.STRIKE)
            return multi.withCall(PitchForecastModel.Call.UNCERTAIN);
        return multi;
    }
}
