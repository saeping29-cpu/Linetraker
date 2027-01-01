package com.example.linetracker;

/** Causal learned ETA with a guarded physics fallback. Only the timing
 * path is affected; the measured display center is unchanged. */
public final class DeadlineLearningEngine {
    private final AdaptiveTimingEngine physics=new AdaptiveTimingEngine();
    private final CausalPitchMemory memory=new CausalPitchMemory();
    private final LateralPitchMemory lateral=new LateralPitchMemory();
    private final boolean learnLateral;
    public DeadlineLearningEngine(){this(false);}
    public DeadlineLearningEngine(boolean learnLateral){this.learnLateral=learnLateral;}
    public void resetPitch(){physics.resetPitch();memory.resetPitch();lateral.resetPitch();}
    public int trainingExamples(){return memory.size();}
    public String snapshot(){return memory.snapshot();}
    public boolean restore(String s){return memory.restore(s);}
    public void clearLearning(){memory.clear();physics.resetPitch();lateral.resetPitch();}
    public PitchForecastModel.Forecast forecast(TemporalBallTracker.Track track,double left,double right,double top,double target){
        if(track==null)return null;
        var p=track.points();
        var last=p.get(p.size()-1);var first=p.get(0);
        var base=physics.forecast(track,left,right,top,target);
        if(last.y>=target){
            memory.observe(track,top,target);
            if(learnLateral)lateral.observe(track,target,null,Double.NaN);
            return base;
        }
        var e=memory.estimate(track,top,target);
        memory.observe(track,top,target);
        if(e==null||e.uncertainty>40){
            if(learnLateral&&base!=null&&!base.crossed){
                double vx=(last.x-first.x)/(double)Math.max(1,last.time-first.time);
                lateral.observe(track,target,LateralPitchMemory.feature(track,left,right,target,base.etaMs,vx),base.crossingX);
            }
            return base;
        }
        double eta=e.eta;
        if(base!=null&&!base.crossed){
            double w=e.uncertainty<=20?1.0:e.uncertainty<=30?.90:.70;
            eta=w*eta+(1-w)*base.etaMs;
        }
        if(!Double.isFinite(eta)||eta<5||eta>230)return base;
        // Lateral motion is fit against time, so changing ETA changes projected X.
        int n=p.size();double sw=0,st=0,sx=0,stt=0,stx=0;
        for(var q:p){double t=q.time-last.time,w=.5+q.score;sw+=w;st+=w*t;sx+=w*q.x;stt+=w*t*t;stx+=w*t*q.x;}
        double den=sw*stt-st*st;if(den<1)return base;
        double vx=(sw*stx-st*sx)/den,inter=(sx-vx*st)/sw;
        double x=inter+vx*eta,err=0;
        for(var q:p)err+=Math.pow(q.x-(inter+vx*(q.time-last.time)),2);
        err=Math.sqrt(err/n);
        double uncertainty=5.5+(n==2?2:1)+Math.abs(vx)*Math.max(9,e.uncertainty)
            +(1+err)*Math.min(5,eta/Math.max(18,last.time-first.time));
        uncertainty=Math.max(7,Math.min(48,uncertainty));
        if(learnLateral){
            double[] features=LateralPitchMemory.feature(track,left,right,target,eta,vx);
            var le=lateral.estimate(features);
            lateral.observe(track,target,features,x);
            if(le!=null&&le.sigma()<=17){
                x+=le.correction()*.85;
                // Empirical residual width is an additional conservative bound.
                uncertainty=Math.max(7,Math.max(le.sigma()*1.45,uncertainty*.70));
            }
        }
        var call=x-uncertainty>=left&&x+uncertainty<=right?PitchForecastModel.Call.STRIKE:
            x+uncertainty<left||x-uncertainty>right?PitchForecastModel.Call.BALL:PitchForecastModel.Call.UNCERTAIN;
        if(base!=null&&base.call==PitchForecastModel.Call.BALL&&call==PitchForecastModel.Call.STRIKE)
            call=PitchForecastModel.Call.UNCERTAIN;
        double velocity=(last.y-first.y)/(double)Math.max(1,last.time-first.time);
        return new PitchForecastModel.Forecast(track.id,first.time,last.time,last.time+Math.round(eta),
            target,x,uncertainty,eta,Math.min(5,err+1.5),velocity,0,n,call,false,x>=left&&x<=right);
    }
}
