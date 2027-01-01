package com.example.linetracker;
import java.util.*;

/** Virtual-clock replay. Generates both true ball evidence and distractors;
 * all variants receive identical frames. No pixels/game engine or touch API
 * are emulated; crossing is a geometric proxy, NOT game hit success. */
public final class AdaptiveFlightSimulation {
    static final double TARGET=194, LEFT=31, RIGHT=121;
    static final GameStrikeZoneDetector.Zone Z=new GameStrikeZoneDetector.Zone(31,92,121,211,70);
    static final class Frame {
        long t,ready;List<TemporalBallTracker.Sample> samples=new ArrayList<>();
        int trueX=-999,trueY=-999;
        Frame(long t,long ready){this.t=t;this.ready=ready;}
    }
    static final class Pitch {
        List<Frame> frames=new ArrayList<>();boolean strike,empty;double crossing,delay;
    }
    static record Scenario(String name,int fps,int minAge,int maxAge,double drop,int family,boolean clutter,boolean weak,int latency){}
    static final Scenario[] SCENARIOS={
        new Scenario("fast_40fps",40,20,40,0,0,true,false,70),
        new Scenario("fast_60fps",60,8,20,0,0,true,false,70),
        new Scenario("perspective_40fps",40,20,40,0,1,true,false,70),
        new Scenario("slow_linear_40fps",40,20,40,0,2,true,false,70),
        new Scenario("weak_dropout_40fps",40,25,55,.12,0,true,true,70),
        new Scenario("boundary_curve_40fps",40,20,40,.05,3,true,true,70),
        new Scenario("no_ball",40,20,40,0,4,true,true,70),
        new Scenario("fast_lower_delay",40,12,25,.03,0,true,false,40),
        new Scenario("mixed_holdout",45,15,45,.06,5,true,true,55),
        new Scenario("fast_low_capture_age",40,5,12,.03,0,true,false,70),
        new Scenario("fast_60fps_delay40",60,5,12,.03,0,true,false,40),
        new Scenario("fast_60fps_delay25",60,5,12,.03,0,true,false,25),
        new Scenario("weak_60fps_delay25",60,5,12,.12,0,true,true,25),
        new Scenario("boundary_60fps_delay40",60,5,12,.05,3,true,true,40),
        new Scenario("hard_clutter_mixed",45,15,45,.06,5,true,true,55),
        new Scenario("hard_clutter_empty",45,15,45,0,4,true,true,55),
        new Scenario("slow_capture_30fps",30,30,65,.08,5,true,true,70),
        new Scenario("fast_90fps",90,5,15,.03,0,true,false,40),
        new Scenario("delayed_frames",45,55,85,.05,1,true,false,70),
        new Scenario("high_input_latency",60,8,20,.03,0,true,false,110)
    };
    static double clamp(double x,double lo,double hi){return Math.max(lo,Math.min(hi,x));}
    static double progress(double u,int family,double pow,double curve){
        return family==1?u/(1+curve*(1-u)):family==2?u:Math.pow(u,pow);
    }
    static Pitch generate(Random r,Scenario sc,int index){
        Pitch p=new Pitch();p.empty=sc.family==4;
        p.strike=!p.empty&&r.nextDouble()<.65;
        double end=p.strike?46+r.nextDouble()*60:r.nextBoolean()?17+r.nextDouble()*10:126+r.nextDouble()*10;
        if(sc.family==3)end=p.strike?r.nextBoolean()?31+r.nextDouble()*12:109+r.nextDouble()*12:r.nextBoolean()?22+r.nextDouble()*9:121+r.nextDouble()*9;
        int family=sc.family==5?r.nextInt(3):sc.family;
        double base=82+r.nextDouble()*16,power=1.65+r.nextDouble()*1.25,curve=.8+r.nextDouble()*2.4;
        double duration=family==2?200+r.nextDouble()*150:125+r.nextDouble()*120;
        if(sc.family==5&&r.nextDouble()<.25)duration*=1.35;
        double f=(TARGET-base)/(228-base);
        double u=family==1?f*(1+curve)/(1+f*curve):family==2?f:Math.pow(f,1/power);
        double start=10000+index*1000L;p.crossing=start+duration*u;p.delay=sc.latency;
        double cadence=1000.0/sc.fps,phase=r.nextDouble()*cadence;
        int staticX=56+r.nextInt(41),staticY=86+r.nextInt(37),movingX=37+r.nextInt(79),movingY=70+r.nextInt(35);
        double drift=(r.nextDouble()-.5)*.13,driftY=.02+r.nextDouble()*.16;
        boolean correlated=sc.clutter&&r.nextDouble()<.33;
        boolean hard=sc.name.startsWith("hard_");
        long lastReady=0;
        for(double t=phase-(hard?100:0);t<=duration;t+=cadence){
            long capture=(long)(start+Math.round(t));
            long ready=Math.max(lastReady+1,capture+sc.minAge+r.nextInt(sc.maxAge-sc.minAge+1));lastReady=ready;
            Frame frame=new Frame(capture,ready);p.frames.add(frame);
            double q=Math.max(0,t/duration),y=base+(228-base)*progress(q,family,power,curve);
            double x=76+(end-76)*(q/u);
            if(sc.family==3||sc.family==5)x+=(r.nextDouble()-.5)*.7+7*Math.sin(Math.PI*q/u);
            if(t>=0&&!p.empty&&r.nextDouble()>=sc.drop){
                int px=(int)Math.round(x+r.nextGaussian()*(sc.weak?1.1:.65)),py=(int)Math.round(y+r.nextGaussian()*(sc.weak?1.1:.65));
                double score=sc.weak?clamp(.55+r.nextGaussian()*.19,.20,.98):clamp(.83+r.nextGaussian()*.09,.45,.98);
                double motion=clamp(.65+r.nextGaussian()*.18,.12,1);
                // Perspective-inspired width, noisy and unavailable in some frames.
                double diameter=r.nextDouble()<.25?Double.NaN:clamp(2.6+7*(y-base)/(228-base)+r.nextGaussian()*.45,2,15);
                double stretch=q>.45?1.7+r.nextDouble():1,dx=(end-76)/(duration*u),dy=(228-base)/duration;
                double norm=Math.hypot(dx,dy);
                frame.samples.add(new TemporalBallTracker.Sample(new BallTrackletSelector.Observation(capture,px,py,score),motion,diameter,stretch,dx/norm,dy/norm));
                frame.trueX=px;frame.trueY=py;
            }
            if(sc.clutter){
                // Bright stationary background can have high single-frame confidence.
                frame.samples.add(new TemporalBallTracker.Sample(new BallTrackletSelector.Observation(capture,staticX+r.nextInt(3)-1,staticY+r.nextInt(3)-1,.65+r.nextDouble()*.26),.05+r.nextDouble()*.17,Double.NaN,0,Double.NaN,Double.NaN));
                if(correlated){
                    frame.samples.add(new TemporalBallTracker.Sample(new BallTrackletSelector.Observation(capture,(int)(movingX+drift*t+r.nextGaussian()),(int)(movingY+driftY*t+r.nextGaussian()),.30+r.nextDouble()*.35),.22+r.nextDouble()*.35,Double.NaN,0,Double.NaN,Double.NaN));
                }
                if(hard && correlated && t>=-30){
                    int xx=(int)(movingX+drift*t+r.nextGaussian());
                    int yy=(int)(movingY+Math.max(0,t)*.35+r.nextGaussian());
                    double ds=r.nextDouble()<.45?Double.NaN:clamp(3.5+.006*Math.max(0,t)+r.nextGaussian()*.65,2,8);
                    frame.samples.add(new TemporalBallTracker.Sample(new BallTrackletSelector.Observation(capture,xx,yy,.43+r.nextDouble()*.36),.35+r.nextDouble()*.42,ds,1,Double.NaN,Double.NaN));
                }
                for(int j=0;j<5;j++){
                    int a=20+r.nextInt(112),b=45+r.nextInt(175);
                    double score=.20+r.nextDouble()*.46,motion=r.nextDouble()*.55;
                    frame.samples.add(new TemporalBallTracker.Sample(new BallTrackletSelector.Observation(capture,a,b,score),motion,Double.NaN,0,Double.NaN,Double.NaN));
                }
            }
            Collections.shuffle(frame.samples,r);
        }
        return p;
    }
    static class Outcome {
        double dispatch=Double.NaN;
        int observed,correct,falseTrack,earlyTrack,eligible,trueFrame;
        double sumFirst=0;
    }
    static Outcome run(Pitch p,int mode,AdaptiveFlightModel bank,AdaptiveTimingEngine fusion,DeadlineLearningEngine learned,CrossingErrorCalibration calibration,OrdinalTtcModel ordinal){
        Outcome out=new Outcome();
        ReleaseBallTracker baseline=new ReleaseBallTracker();
        TemporalBallTracker temporal=new TemporalBallTracker(mode==9||mode==12,mode==41||mode==43);
        PitchForecastModel classic=new PitchForecastModel();
        StrikeDecisionPolicy policy=new StrikeDecisionPolicy();
        CrossingStabilizer smoother=new CrossingStabilizer();
        DeadlineAwareStabilizer newer=new DeadlineAwareStabilizer();
        PitchForecastModel.Forecast pending=null,rawPending=null;
        long due=-1,active=-1;bank.resetPitch();fusion.resetPitch();learned.resetPitch();
        for(Frame frame:p.frames){
            long now=frame.ready;
            if(!Double.isFinite(out.dispatch)&&pending!=null&&due<=now){
                long wake=due+3;
                if(SwingDeadline.decide(pending,wake,(long)p.delay)==SwingDeadline.Action.FIRE&&policy.evaluate(rawPending,null,wake)==PitchForecastModel.Call.STRIKE)out.dispatch=wake;
                pending=null;rawPending=null;due=-1;smoother.reset();newer.reset();
            }
            List<BallTrackletSelector.Observation> pts=null;long id=-1;boolean confirmed=false;
            TemporalBallTracker.Track tr=null;
            if(mode==0||mode==5){
                ArrayList<BallTrackletSelector.Observation> candidates=new ArrayList<>();
                for(var q:frame.samples)candidates.add(q.point);
                var result=baseline.select(candidates,Z,frame.t);confirmed=result!=null;
                if(result==null)result=baseline.tentative(frame.t);
                if(result!=null){pts=result.points;id=result.id;}
                if(mode==5 && pts!=null) {
                    List<TemporalBallTracker.Sample> ss=new ArrayList<>();
                    for(var q:pts) {
                        TemporalBallTracker.Sample found=null;
                        for(var s:frame.samples)if(s.point==q){found=s;break;}
                        ss.add(found!=null?found:new TemporalBallTracker.Sample(q,.5,Double.NaN,0,Double.NaN,Double.NaN));
                    }
                    tr=new TemporalBallTracker.Track(id,ss,1);
                }
            }else{
                tr=temporal.update(frame.samples,Z,frame.t);
                if(tr!=null){pts=tr.points();id=tr.id;confirmed=pts.size()>=3;}
            }
            if(frame.trueX!=-999)out.trueFrame++;
            if(pts==null){
                if(pending!=null&&!SwingDeadline.canBridgeMissing(pending,now,(long)p.delay,false)){
                    pending=null;rawPending=null;due=-1;smoother.reset();newer.reset();
                }
                continue;
            }
            out.observed++;
            var last=pts.get(pts.size()-1);
            boolean matched=frame.trueX!=-999&&Math.hypot(last.x-frame.trueX,last.y-frame.trueY)<=2;
            if(matched){out.correct++;if(frame.t<=p.crossing-p.delay-frame.ready+frame.t)out.earlyTrack++;}else out.falseTrack++;
            if(id!=active){
                classic.reset();calibration.resetPitch();ordinal.resetPitch();active=id;
                pending=null;rawPending=null;due=-1;smoother.reset();newer.reset();policy.reset();
            }
            PitchForecastModel.Forecast f;
            if(mode==0||mode==1){
                f=EarlyArrivalModel.estimate(id,pts,LEFT,RIGHT,Z.top,TARGET,null);
                if(confirmed){
                    PitchForecastModel.Forecast conventional=null;
                    for(var q:pts)if(q.time>classic.latestObservedMs())conventional=classic.observe(q.time,q.x,q.y,q.score,LEFT,RIGHT,TARGET);
                    if(conventional==null)conventional=classic.earlyFallback(last.time,LEFT,RIGHT,TARGET);
                    f=EarlyArrivalModel.select(f,conventional,id,pts);
                }
            } else if(mode>=8){f=learned.forecast(tr,LEFT,RIGHT,Z.top,TARGET);if(mode==28||mode>=40)f=calibration.update(tr,f,LEFT,RIGHT,TARGET,1);
                if(mode>=14)f=PitchEvidenceGuard.apply(f,tr,mode==14?1:2);
                if(mode==42||mode==43)f=ordinal.update(tr,f,TARGET);}
            else if(mode>=6)f=fusion.forecast(tr,LEFT,RIGHT,Z.top,TARGET);
            else f=bank.forecast(tr,LEFT,RIGHT,Z.top,TARGET);
            if(Double.isFinite(out.dispatch))continue;
            if(f!=null&&f.crossed){pending=null;rawPending=null;due=-1;smoother.reset();newer.reset();continue;}
            if(f==null){
                if(pending!=null&&!SwingDeadline.canBridgeMissing(pending,now,(long)p.delay,false)){
                    pending=null;rawPending=null;due=-1;smoother.reset();newer.reset();
                }
                continue;
            }
            if(policy.evaluate(f,null,now)!=PitchForecastModel.Call.STRIKE){
                pending=null;rawPending=null;due=-1;smoother.reset();newer.reset();continue;
            }
            out.eligible++;
            var d=mode==11?f.withCall(PitchForecastModel.Call.STRIKE):mode>=10?newer.update(f.withCall(PitchForecastModel.Call.STRIKE),id,now,(long)p.delay).forecast:smoother.update(f.withCall(PitchForecastModel.Call.STRIKE),id,now,(long)p.delay).forecast;
            if(d==null){pending=null;rawPending=null;due=-1;continue;}
            var act=SwingDeadline.decide(d,now,(long)p.delay);
            if(act==SwingDeadline.Action.FIRE)out.dispatch=now;
            else if(act==SwingDeadline.Action.WAIT){pending=d;rawPending=f;due=SwingDeadline.due(d,(long)p.delay);}
            else{pending=null;rawPending=null;due=-1;smoother.reset();newer.reset();}
        }
        if(!Double.isFinite(out.dispatch)&&pending!=null&&SwingDeadline.decide(pending,due+3,(long)p.delay)==SwingDeadline.Action.FIRE&&policy.evaluate(rawPending,null,due+3)==PitchForecastModel.Call.STRIKE)out.dispatch=due+3;
        return out;
    }
    static void report(Scenario sc,int n,long seed,int mode){
        Random r=new Random(seed),warm=new Random(seed^0x31fe128aL);
        AdaptiveFlightModel bank=new AdaptiveFlightModel(mode>=3,mode==4);
        AdaptiveTimingEngine fusion=new AdaptiveTimingEngine();
        DeadlineLearningEngine learned=new DeadlineLearningEngine(mode==13);
        // Different simulated pitches (no test labels) to warm the session memory.
        if(mode==4||mode==6)for(int i=0;i<160;i++)run(generate(warm,sc,i),mode,bank,fusion,learned,new CrossingErrorCalibration(),new OrdinalTtcModel());
        CrossingErrorCalibration calibration=new CrossingErrorCalibration();
        OrdinalTtcModel ordinal=new OrdinalTtcModel();
        int strikes=0,balls=0,empty=0,good=0,wrong=0,ghost=0,fire=0,strikeFire=0,obs=0,correct=0,truth=0,early=0;
        double errors=0;
        for(int i=0;i<n;i++){
            var p=generate(r,sc,i+1000);var o=run(p,mode,bank,fusion,learned,calibration,ordinal);
            if(p.empty)empty++;else if(p.strike)strikes++;else balls++;
            obs+=o.observed;correct+=o.correct;truth+=o.trueFrame;early+=o.earlyTrack;
            if(Double.isFinite(o.dispatch)){
                fire++;
                double e=o.dispatch+p.delay-p.crossing;
                if(p.empty)ghost++;else if(!p.strike)wrong++;
                else{strikeFire++;errors+=Math.abs(e);if(Math.abs(e)<=20)good++;}
            }
        }
        System.out.printf(Locale.ROOT,"%s mode=%d strikes=%d balls=%d empty=%d good=%d fired=%d wrong=%d ghost=%d mae=%.1f matched=%d/%d observed=%d early=%d memory=%d%n",
            sc.name,mode,strikes,balls,empty,good,fire,wrong,ghost,strikeFire==0?Double.NaN:errors/strikeFire,correct,truth,obs,early,mode>=8?learned.trainingExamples():mode>=6?fusion.trainingExamples():bank.trainingExamples());
    }
    public static void main(String[] args){
        long seed=args.length>0?Long.parseLong(args[0]):72591;
        int n=args.length>1?Integer.parseInt(args[1]):500;
        int from=args.length>2?Integer.parseInt(args[2]):0,to=args.length>3?Integer.parseInt(args[3]):7;
        for(int mode=from;mode<=to;mode++)for(Scenario sc:SCENARIOS)report(sc,n,seed,mode);
    }
}
