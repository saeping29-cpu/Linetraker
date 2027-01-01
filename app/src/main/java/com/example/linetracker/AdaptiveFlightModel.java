package com.example.linetracker;

import java.util.*;

/** Adaptive multiple-motion bank: likelihood-weighted linear, accelerated,
 * perspective, apparent-size arrival models. Unlike a classical IMM Kalman
 * implementation, hypotheses are refit to the same short measured history.
 * All forecasts are causal. */
public final class AdaptiveFlightModel {
    private final FlightPatternMemory memory=new FlightPatternMemory();
    private boolean useSize=true,useLearning=true;
    public AdaptiveFlightModel(){}
    public AdaptiveFlightModel(boolean size,boolean learning){useSize=size;useLearning=learning;}
    public void resetPitch(){memory.resetPitch();}
    public int trainingExamples(){return memory.size();}
    static final class Candidate {
        final double eta,error,weight;
        Candidate(double eta,double error,double weight){this.eta=eta;this.error=error;this.weight=weight;}
    }
    private static double clamp(double v,double min,double max){return Math.max(min,Math.min(max,v));}
    private static double phase(double y,double origin,double target,int model,double param){
        double f=(y-origin)/(target-origin);
        if(f<-.03||f>1.5)return Double.NaN;
        f=Math.max(.0005,f);
        return model==0?f:model==1?Math.pow(f,1/param):f*(1+param)/(1+f*param);
    }
    private static double position(double u,double origin,double target,int model,double param){
        u=Math.max(0,u);
        double f=model==0?u:model==1?Math.pow(u,param):u/Math.max(.15,1+param*(1-u));
        return origin+(target-origin)*f;
    }
    static Candidate fit(List<TemporalBallTracker.Sample> l,double origin,double target,int model,double param,double prior){
        int n=l.size();long end=l.get(n-1).point.time;
        double sum=0,su=0,st=0,suu=0,sut=0;
        for(var s:l){
            double u=phase(s.point.y,origin,target,model,param);if(!Double.isFinite(u))return null;
            double t=s.point.time-end,w=.5+s.point.score;
            sum+=w;su+=w*u;st+=w*t;suu+=w*u*u;sut+=w*u*t;
        }
        double den=sum*suu-su*su;if(den<1e-9)return null;
        double duration=(sum*sut-su*st)/den,t0=(st-duration*su)/sum;
        double eta=t0+duration;
        if(duration<55||duration>420||eta<4||eta>240||t0>5)return null;
        // Reject hypotheses whose release is inexplicably much earlier than a
        // near-release observation, rather than choosing a model from two points blindly.
        double e=0;for(var s:l){
            double pred=position((s.point.time-end-t0)/duration,origin,target,model,param);
            e+=Math.pow(pred-s.point.y,2);
        }
        e=Math.sqrt(e/n);
        double w=prior*Math.exp(-.5*Math.pow(e/2.0,2));
        if(duration>300)w*=Math.exp(-(duration-300)/70);
        if(n==2&&model==0&&eta>160)w*=.65;
        return new Candidate(eta,e,w);
    }
    static Candidate diameter(List<TemporalBallTracker.Sample> l,double target,double priorEta){
        int n=l.size();var end=l.get(n-1);if(!Double.isFinite(end.diameter)||end.diameter<2||end.diameter>20)return null;
        var a=l.get(Math.max(0,n-3));long dt=end.point.time-a.point.time;
        if(dt<18||!Double.isFinite(a.diameter)||a.diameter<2||
                end.diameter/a.diameter<1.12||end.diameter/a.diameter>3)return null;
        // Inverse apparent diameter is approximately linear in depth under perspective.
        // The screen-line diameter is not known a priori: use only as a weak,
        // local estimate with an explicitly calibrated target size range.
        double v=(1/a.diameter-1/end.diameter)/dt;
        if(v<=0)return null;
        double d=target-end.point.y;
        double dy=end.point.y-a.point.y;
        if(d<=0||dy<6)return null;
        // Fit the empirical relation between apparent diameter and screen y.
        double targetSize=end.diameter+(end.diameter-a.diameter)*d/dy;
        if(targetSize<=end.diameter||targetSize>28)return null;
        double eta=(1/end.diameter-1/targetSize)/v;
        if(eta<4||eta>200||Math.abs(eta-priorEta)>Math.max(30,priorEta*.55))return null;
        return new Candidate(eta,1.5,.25);
    }
    private static double weightedMedian(List<Candidate> candidates){
        candidates.sort(Comparator.comparingDouble(c->c.eta));
        double sum=0;for(Candidate c:candidates)sum+=c.weight;
        double v=0;for(Candidate c:candidates){v+=c.weight;if(v>=sum*.5)return c.eta;}
        return candidates.get(candidates.size()-1).eta;
    }
    public PitchForecastModel.Forecast forecast(TemporalBallTracker.Track track,double left,double right,double top,double target){
        if(track==null||right<=left)return null;
        var l=track.samples;int n=l.size();if(n<2)return null;
        var a=l.get(n-2).point;var b=l.get(n-1).point;var first=l.get(0).point;
        double dt=b.time-a.time,dy=b.y-a.y,d=target-b.y;
        if(d<=0){memory.observe(track,target,null,Double.NaN);return null;}
        if(dt<9||dy<1||dy/dt<.06||dy/dt>2.8||b.y-first.y<3){memory.observe(track,target,null,Double.NaN);return null;}
        double speed=dy/dt,v0=(b.y-first.y)/Math.max(1,b.time-first.time);
        double accel=0;
        if(n>=3){
            var c=l.get(n-3).point;
            double old=(a.y-c.y)/(double)Math.max(1,a.time-c.time);
            accel=2*(speed-old)/Math.max(1,b.time-c.time);
        }
        ArrayList<Candidate> candidates=new ArrayList<>();
        // Linear model uses arbitrary origin for parameterization. Broad span
        // of scene-specific release heights prevents single-origin overfit.
        var linear=fit(l,Math.min(top-25,first.y-4),target,0,1,1.1);
        if(linear!=null)candidates.add(linear);
        double[] origins={top-13,top-7,top-1,top+5};
        for(double origin:origins){
            for(double p:new double[]{1.5,2,2.5,3}){
                Candidate c=fit(l,origin,target,1,p,.24);if(c!=null)candidates.add(c);
            }
            for(double p:new double[]{.8,1.7,2.8}){
                Candidate c=fit(l,origin,target,2,p,.22);if(c!=null)candidates.add(c);
            }
        }
        if(candidates.isEmpty()){memory.observe(track,target,null,Double.NaN);return null;}
        double eta=weightedMedian(candidates);
        // A stable measured speed, persistent over at least three observations,
        // is evidence for the linear model rather than a fixed acceleration prior.
        boolean steady=linear!=null && n==2 && speed>=.34 && d/speed>=125;
        if(steady)eta=linear.eta;
        if(n>=3&&linear!=null&&Math.abs(speed-v0)<Math.max(.12,.25*v0)&&linear.error<2.4){
            eta=linear.eta;steady=true;
        }
        if(useSize&&!steady){
            Candidate s=diameter(l,target,eta);
            if(s!=null)eta=.83*eta+.17*s.eta;
        }
        double[] feat={d/100,speed/.8,v0/.8,clamp(accel/.02,-1,2),(first.y-top)/25};
        double raw=eta;
        if(useLearning&&!steady)eta+=memory.correction(feat);
        memory.observe(track,target,feat,raw);
        if(!Double.isFinite(eta)||eta<4||eta>220)return null;
        // Fit lateral position versus time, not vertical displacement.
        double s=0,st=0,sx=0,stt=0,stx=0;
        for(var q:l){
            double t=q.point.time-b.time,w=.5+q.point.score;
            s+=w;st+=w*t;sx+=w*q.point.x;stt+=w*t*t;stx+=w*t*q.point.x;
        }
        double den=s*stt-st*st;if(den<1)return null;
        double vx=(s*stx-st*sx)/den,inter=(sx-vx*st)/s,x=inter+vx*eta;
        double residual=0;
        for(var q:l)residual+=Math.pow(q.point.x-(inter+vx*(q.point.time-b.time)),2);
        residual=Math.sqrt(residual/n);
        double spread=0,weight=0;
        for(Candidate c:candidates){spread+=c.weight*Math.abs(c.eta-raw);weight+=c.weight;}
        spread/=Math.max(1e-6,weight);
        double cum=0,q10=raw,q90=raw;boolean got10=false;
        for(Candidate c:candidates){
            cum+=c.weight;
            if(!got10&&cum>=weight*.10){q10=c.eta;got10=true;}
            if(cum>=weight*.90){q90=c.eta;break;}
        }
        double wide=Math.max(Math.abs(eta-q10),Math.abs(q90-eta));
        double uncertainty=5.5+(n==2?4:2)+Math.abs(vx)*Math.max(12,steady?spread:wide)+
                (1+residual)*Math.min(4,eta/Math.max(20,b.time-first.time));
        uncertainty=clamp(uncertainty,7,48);
        double quality=Math.min(5,1.5+residual);
        var call=x-uncertainty>=left&&x+uncertainty<=right?PitchForecastModel.Call.STRIKE:
            x+uncertainty<left||x-uncertainty>right?PitchForecastModel.Call.BALL:PitchForecastModel.Call.UNCERTAIN;
        return new PitchForecastModel.Forecast(track.id,first.time,b.time,b.time+Math.round(eta),target,x,uncertainty,eta,
                quality,speed,accel,n,call,false,x>=left&&x<=right);
    }
}
