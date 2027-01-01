package com.example.linetracker;

import java.util.*;

/** Deterministic virtual-clock test. Uses the production release, forecast, policy,
 * stabilization and deadline classes. Does not emulate Android or image detection. */
public final class SwingTimingSimulation {
    static final double TARGET=194, LEFT=31, RIGHT=121;
    static final GameStrikeZoneDetector.Zone Z=new GameStrikeZoneDetector.Zone(31,92,121,211,70);
    static final class Sample {
        long capture,ready; int x,y; double score;
        Sample(long t,long ready,int x,int y,double s){capture=t;this.ready=ready;this.x=x;this.y=y;score=s;}
    }
    static final class Case {
        int id; boolean strike; double cross, endX, power, duration, cadence, delay;
        List<Sample> samples=new ArrayList<>();
    }
    static final class Outcome {
        boolean fired; double dispatch=Double.NaN; String reason="no_release"; int forecasts, calls;
    }
    static Case generate(Random r,int id,double fps,int minAge,int maxAge,double drop,int family) {
        Case c=new Case();c.id=id;c.strike=r.nextDouble()<.65;
        c.endX=c.strike?46+r.nextDouble()*60:(r.nextBoolean()?19+r.nextDouble()*8:125+r.nextDouble()*8);
        if(family==3) c.endX=c.strike?(r.nextBoolean()?31+r.nextDouble()*12:109+r.nextDouble()*12):
            (r.nextBoolean()?23+r.nextDouble()*8:121+r.nextDouble()*8);
        c.power=1.7+r.nextDouble()*1.15;c.duration=120+r.nextDouble()*100;
        if(family==4)c.duration=200+r.nextDouble()*150;
        c.cadence=1000/fps;c.delay=70;
        double base=family==0?90:82+r.nextDouble()*16;
        double curve=1+r.nextDouble()*2;
        double fraction=(TARGET-base)/(228-base);
        double u=family==2?fraction*(1+curve)/(1+fraction*curve):family==4?fraction:Math.pow(fraction,1/c.power);
        c.cross=10000+c.duration*u;
        double phase=r.nextDouble()*c.cadence;
        long lastReady=0;
        for(double t=phase;t<=c.duration;t+=c.cadence) {
            if(r.nextDouble()<drop)continue;
            double u0=t/c.duration;
            double progress=family==2?u0/(1+curve*(1-u0)):family==4?u0:Math.pow(u0,c.power);
            double y=base+(228-base)*progress;
            double x=76+(c.endX-76)*(u0/u);
            long capture=10000+Math.round(t);
            long ready=capture+minAge+r.nextInt(maxAge-minAge+1);
            // Preserve capture order, as a serial image processing pipeline would.
            ready=Math.max(ready,lastReady+1);lastReady=ready;
            c.samples.add(new Sample(capture,ready,(int)Math.round(x+r.nextGaussian()*(family==3?1.5:.65)),
                (int)Math.round(y+r.nextGaussian()*(family==3?1.5:.65)),.84));
        }
        return c;
    }
    static Outcome run(Case c, int mode) {
        Outcome o=new Outcome();
        ReleaseBallTracker tracker=new ReleaseBallTracker();
        PitchForecastModel model=new PitchForecastModel();
        StrikeDecisionPolicy policy=new StrikeDecisionPolicy();
        CrossingStabilizer smoother=new CrossingStabilizer();
        PitchForecastModel.Forecast pending=null,rawPending=null;
        long due=-1,release=-1;
        ArrayList<BallTrackletSelector.Observation> earlyPoints=new ArrayList<>();
        for(Sample s:c.samples) {
            if(pending!=null && due<=s.ready) {
                long wake=due+3;
                if(SwingDeadline.decide(pending,wake,70)==SwingDeadline.Action.FIRE &&
                   policy.evaluate(rawPending,null,wake)==PitchForecastModel.Call.STRIKE){
                    o.fired=true;o.dispatch=wake;o.reason="dispatch";return o;
                }
                pending=null;rawPending=null;due=-1;smoother.reset();o.reason="expired";
            }
            var obs=new BallTrackletSelector.Observation(s.capture,s.x,s.y,s.score);
            var track=tracker.select(Collections.singletonList(obs),Z,s.capture);
            earlyPoints.add(obs);
            if(earlyPoints.size()>2)earlyPoints.remove(0);
            boolean earlyMode=mode>=2;
            if(track==null && !earlyMode) {
                if(pending==null)o.reason="no_release";
                continue;
            }
            boolean confirmed=track!=null;
            if(mode==5 && track==null)track=tracker.tentative(s.capture);
            if(mode==5 && track==null){o.reason="no_release";continue;}
            if(earlyMode && mode!=5 && (earlyPoints.size()<2 ||
                earlyPoints.get(0).y<37 || earlyPoints.get(0).y>128 ||
                Math.abs(earlyPoints.get(0).x-76)>58)) {o.reason="no_release";continue;}
            PitchForecastModel.Forecast f=null;
            if(!earlyMode) {
                for(var p:track.points)if(p.time>model.latestObservedMs())
                    f=model.observe(p.time,p.x,p.y,p.score,LEFT,RIGHT,TARGET);
                if(f==null)f=model.earlyFallback(track.points.get(track.points.size()-1).time,LEFT,RIGHT,TARGET);
                if(mode==1) f=PerspectiveExperiment.fit(track.points,track.id,LEFT,RIGHT,TARGET,90);
            } else {
                double accel=mode==2?.0033:mode==3?.0015:.006;
                f=mode==5?EarlyArrivalModel.estimate(track.id,track.points,LEFT,RIGHT,Z.top,TARGET,null):
                    TwoPointTiming.fit(earlyPoints,1,LEFT,RIGHT,TARGET,accel);
            }
            if(mode==5 && confirmed){
                PitchForecastModel.Forecast normal=null;
                for(var p:track.points)if(p.time>model.latestObservedMs())
                    normal=model.observe(p.time,p.x,p.y,p.score,LEFT,RIGHT,TARGET);
                if(normal==null)normal=model.earlyFallback(track.points.get(track.points.size()-1).time,LEFT,RIGHT,TARGET);
                f=EarlyArrivalModel.select(f,normal,track.id,track.points);
            }
            if(f==null || f.crossed) {
                if(pending!=null && !SwingDeadline.canBridgeMissing(pending,s.ready,70,false)){
                    pending=null;rawPending=null;due=-1;smoother.reset();
                }
                o.reason=f==null?"no_forecast":"crossed";continue;
            }
            o.forecasts++;
            var call=policy.evaluate(f,null,s.ready);
            if(call!=PitchForecastModel.Call.STRIKE) {
                pending=null;rawPending=null;due=-1;smoother.reset();
                o.reason="not_strike";continue;
            }
            o.calls++;
            var candidate=f.withCall(call);
            var d=(mode==0||mode==5)?smoother.update(candidate,track.id,s.ready,70).forecast:candidate;
            if(d==null){pending=null;due=-1;smoother.reset();continue;}
            var action=SwingDeadline.decide(d,s.ready,70);
            if(action==SwingDeadline.Action.FIRE) {
                o.fired=true;o.dispatch=s.ready;o.reason="dispatch";return o;
            }
            if(action==SwingDeadline.Action.WAIT) {
                pending=d;rawPending=f;release=earlyMode?1:track.id;
                due=SwingDeadline.due(d,70);o.reason="scheduled";
            } else {
                pending=null;rawPending=null;due=-1;smoother.reset();o.reason="late";
            }
        }
        if(pending!=null && SwingDeadline.decide(pending,due+3,70)==SwingDeadline.Action.FIRE &&
           policy.evaluate(rawPending,null,due+3)==PitchForecastModel.Call.STRIKE){
            o.fired=true;o.dispatch=due+3;o.reason="dispatch";
        }
        if(!o.fired && o.reason.equals("scheduled"))o.reason="expired_pending";
        return o;
    }
    static void report(String name,int n,double fps,int lo,int hi,double drop,int mode,int family) {
        Random r=new Random(argsSeed);
        int strikes=0,balls=0,fire=0,good=0,wrong=0,late=0;
        double error=0; Map<String,Integer> reasons=new TreeMap<>();
        for(int i=0;i<n;i++){
            Case c=generate(r,i,fps,lo,hi,drop,family);Outcome o=run(c,mode);
            if(c.strike)strikes++;else balls++;
            if(o.fired){
                fire++;
                double e=o.dispatch+70-c.cross;
                if(c.strike){error+=Math.abs(e);if(Math.abs(e)<=20)good++;else late++;}
                else wrong++;
            }else reasons.merge(o.reason,1,Integer::sum);
        }
        System.out.printf(Locale.ROOT,"%s n=%d strikes=%d balls=%d dispatch=%d contact_within_20ms=%d wrong_ball=%d off_window=%d mean_abs_strike_error_ms=%.1f no_dispatch=%s%n",
            name,n,strikes,balls,fire,good,wrong,late,fire>wrong?error/(fire-wrong):Double.NaN,reasons);
    }
    static long argsSeed=41821;
    public static void main(String[] args) {
        if(args.length>0)argsSeed=Long.parseLong(args[0]);
        for(int mode:new int[]{0,5}){
            System.out.println(new String[]{"V17","POWER_PRIOR","TWO_POINT_A0033","TWO_POINT_A0015","TWO_POINT_A006","V18_ENSEMBLE"}[mode]);
            report("ideal_60fps_age_0_5",1000,60,0,5,0,mode,0);
            report("40fps_age_20_40",1000,40,20,40,0,mode,0);
            report("40fps_age_30_60_drop_10pct",1000,40,30,60,.10,mode,0);
            report("30fps_age_30_60_drop_15pct",1000,30,30,60,.15,mode,0);
            report("40fps_variable_base_power",1000,40,20,40,0,mode,1);
            report("40fps_variable_base_perspective",1000,40,20,40,0,mode,2);
            report("40fps_near_boundary_noisy",1000,40,20,40,0,mode,3);
            report("40fps_slow_linear",1000,40,20,40,0,mode,4);
        }
    }
}
