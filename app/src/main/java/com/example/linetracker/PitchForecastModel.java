package com.example.linetracker;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;

/** Timing/trajectory only. All inputs are measured ball positions from the unchanged detector. */
public final class PitchForecastModel {
    public enum Call { STRIKE, BALL, UNCERTAIN }
    // Allow a bounded processing delay; the deadline policy still rejects
    // gestures after the crossing or outside its 24 ms late window.
    public static final long MAX_FRAME_AGE_MS=90;
    private static final long MAX_GAP=110, NEW_PITCH_GAP=500, WINDOW=210;
    private static final int MAX_POINTS=7;
    private final ArrayDeque<Point> points=new ArrayDeque<>();
    private long lastSeen=-1, pitchId=0;
    private Forecast observedCrossing;
    private static final class Point {
        final long t; final double x,y,score; final BallStreak.Shape shape;
        Point(long t,double x,double y,double score,BallStreak.Shape shape){this.t=t;this.x=x;this.y=y;this.score=score;this.shape=shape;}
    }
    public static final class Forecast {
        public final long pitchId, firstMs, observedAtMs, crossingMs;
        public final double targetY,crossingX,xUncertainty,etaMs,residual,velocityY,accelerationY,rawStrikeProbability;
        public final int samples;
        public final Call call;
        public final boolean crossed, centerInZone;
        Forecast(long pitchId,long firstMs,long observedAtMs,long crossingMs,double targetY,
                 double crossingX,double xUncertainty,double etaMs,double residual,
                 double velocityY,double accelerationY,int samples,Call call,boolean crossed) {
            this(pitchId,firstMs,observedAtMs,crossingMs,targetY,crossingX,xUncertainty,
                etaMs,residual,velocityY,accelerationY,samples,call,crossed,call==Call.STRIKE);
        }
        Forecast(long pitchId,long firstMs,long observedAtMs,long crossingMs,double targetY,
                 double crossingX,double xUncertainty,double etaMs,double residual,
                 double velocityY,double accelerationY,int samples,Call call,boolean crossed,
                 boolean centerInZone) {
            this(pitchId,firstMs,observedAtMs,crossingMs,targetY,crossingX,xUncertainty,
                etaMs,residual,velocityY,accelerationY,samples,call,crossed,centerInZone,Double.NaN);
        }
        Forecast(long pitchId,long firstMs,long observedAtMs,long crossingMs,double targetY,
                 double crossingX,double xUncertainty,double etaMs,double residual,
                 double velocityY,double accelerationY,int samples,Call call,boolean crossed,
                 boolean centerInZone,double rawStrikeProbability) {
            this.rawStrikeProbability=rawStrikeProbability;
            this.centerInZone=centerInZone;
            this.pitchId=pitchId;this.firstMs=firstMs;this.observedAtMs=observedAtMs;
            this.crossingMs=crossingMs;this.targetY=targetY;this.crossingX=crossingX;
            this.xUncertainty=xUncertainty;this.etaMs=etaMs;this.residual=residual;
            this.velocityY=velocityY;this.accelerationY=accelerationY;this.samples=samples;
            this.call=call;this.crossed=crossed;
        }
        /** Stable identity for the independent swing path. */
        public Forecast withPitchId(long id) {
            return new Forecast(id,firstMs,observedAtMs,crossingMs,targetY,crossingX,xUncertainty,
                etaMs,residual,velocityY,accelerationY,samples,call,crossed,centerInZone,rawStrikeProbability);
        }
        /** Preserve the observation timestamp when adjusting only the predicted crossing. */
        public Forecast withCrossing(long crossing) {
            return new Forecast(pitchId,firstMs,observedAtMs,crossing,targetY,crossingX,
                xUncertainty,crossing-observedAtMs,residual,velocityY,accelerationY,samples,
                call,crossed,centerInZone,rawStrikeProbability);
        }
        /** Keep the measured timing and replace only the ball/strike call. */
        public Forecast withCall(Call override) {
            return new Forecast(pitchId,firstMs,observedAtMs,crossingMs,targetY,
                crossingX,xUncertainty,etaMs,residual,velocityY,accelerationY,samples,override,crossed,centerInZone,rawStrikeProbability);
        }
    }
    private final MotionFilter motionFilter=new MotionFilter();

    /** One constant-acceleration Kalman filter per screen axis, in 100 ms time units. */
    private static final class AxisFilter {
        final double[] state=new double[3];
        final double[][] covariance=new double[3][3];
        void initialize(double position) {
            state[0]=position;state[1]=0;state[2]=0;
            for(int i=0;i<3;i++)Arrays.fill(covariance[i],0);
            covariance[0][0]=9;covariance[1][1]=2500;covariance[2][2]=10000;
        }
        void predict(double dt,double jerk) {
            double d2=dt*dt,d3=d2*dt,d4=d3*dt,d5=d4*dt;
            double[][] f={{1,dt,d2*.5},{0,1,dt},{0,0,1}};
            double[][] q={{d5/20,d4/8,d3/6},{d4/8,d3/3,d2/2},{d3/6,d2/2,dt}};
            double[] next=new double[3];double[][] p=new double[3][3];
            for(int i=0;i<3;i++){
                for(int j=0;j<3;j++)next[i]+=f[i][j]*state[j];
                for(int j=0;j<3;j++){
                    p[i][j]=jerk*q[i][j];
                    for(int k=0;k<3;k++)for(int l=0;l<3;l++)
                        p[i][j]+=f[i][k]*covariance[k][l]*f[j][l];
                }
            }
            System.arraycopy(next,0,state,0,3);
            for(int i=0;i<3;i++)System.arraycopy(p[i],0,covariance[i],0,3);
        }
        double innovation(double measurement,double noise) {
            return sq(measurement-state[0])/Math.max(1e-6,covariance[0][0]+noise);
        }
        void update(double measurement,double noise) {
            double variance=covariance[0][0]+noise,error=measurement-state[0];
            double[] gain=new double[3];
            for(int i=0;i<3;i++)gain[i]=covariance[i][0]/variance;
            double[][] p=new double[3][3];
            // Joseph form keeps covariance symmetric and nonnegative under rounding.
            for(int i=0;i<3;i++){
                state[i]+=gain[i]*error;
                for(int j=0;j<3;j++){
                    double v=covariance[i][j]-gain[i]*covariance[0][j]
                        -covariance[i][0]*gain[j]+gain[i]*variance*gain[j];
                    p[i][j]=v;
                }
            }
            for(int i=0;i<3;i++)System.arraycopy(p[i],0,covariance[i],0,3);
        }
        double position(double dt){return state[0]+state[1]*dt+.5*state[2]*dt*dt;}
        double positionVariance(double dt,double jerk){
            double[] h={1,dt,.5*dt*dt};double v=0;
            for(int i=0;i<3;i++)for(int j=0;j<3;j++)v+=h[i]*covariance[i][j]*h[j];
            return Math.max(0,v+jerk*dt*dt*dt*dt*dt/20);
        }
    }
    private static final class MotionFilter {
        final AxisFilter x=new AxisFilter(),y=new AxisFilter();
        long last=-1,first=-1;
        int accepted,rejected;
        void reset(){last=first=-1;accepted=rejected=0;}
        void initialize(long t,double px,double py){
            x.initialize(px);y.initialize(py);last=first=t;accepted=1;rejected=0;
        }
        void observe(long t,double px,double py,double score){
            if(last<0 || t<=last || t-last>MAX_GAP){initialize(t,px,py);return;}
            double dt=(t-last)/100.0;
            x.predict(dt,80);y.predict(dt,180);last=t;
            double noise=sq(1.8+4*(1-clamp(score,0,1)));
            double distance=x.innovation(px,noise)+y.innovation(py,noise);
            if(accepted>=3 && distance>20.25){
                if(++rejected>=3)initialize(t,px,py);
                return;
            }
            x.update(px,noise);y.update(py,noise);
            accepted++;rejected=0;
        }
        double arrival(double target) {
            if(accepted<4 || rejected!=0 || last-first<45)return Double.NaN;
            double d=target-y.state[0],v=y.state[1],a=y.state[2],disc=v*v+2*a*d;
            if(d<=0||v<8||disc<=0)return Double.NaN;
            double dt=2*d/(v+Math.sqrt(disc));
            if(!Double.isFinite(dt)||dt<=0||dt>2.6||v+a*dt<8)return Double.NaN;
            // Uncertainty is in screen units; convert to time at the crossing.
            double sigma=100*Math.sqrt(y.positionVariance(dt,180))/(v+a*dt);
            return sigma<=Math.max(12,dt*100*.24)?dt*100:Double.NaN;
        }
        /** Returns a crossing estimate only after the filter has enough accepted observations. */
        Lateral crossing(double target,double etaMs) {
            if(accepted<4 || rejected!=0 || last-first<35)return null;
            double distance=target-y.state[0],v=y.state[1],a=y.state[2];
            double discriminant=v*v+2*a*distance;
            if(distance<=0 || v<8 || discriminant<=0)return null;
            double dt=2*distance/(v+Math.sqrt(discriminant));
            if(!Double.isFinite(dt)||dt<=0||dt>2.6 || Math.abs(dt*100-etaMs)>Math.max(18,etaMs*.30))
                return null;
            double speed=v+a*dt;
            if(speed<8)return null;
            double dx=x.state[1]+x.state[2]*dt;
            double variance=x.positionVariance(dt,80)+sq(dx/speed)*y.positionVariance(dt,180);
            double uncertainty=Math.sqrt(variance+3);
            double cx=x.position(dt);
            if(!Double.isFinite(cx)||!Double.isFinite(uncertainty))return null;
            return new Lateral(cx,uncertainty);
        }
    }
    public long latestObservedMs(){return lastSeen;}
    public void reset(){points.clear();lastSeen=-1;observedCrossing=null;motionFilter.reset();}
    public void missing(long now){
        if(lastSeen>=0 && now-lastSeen>MAX_GAP){points.clear();observedCrossing=null;motionFilter.reset();}
    }
    private static double sq(double x){return x*x;}
    private static double clamp(double x,double lo,double hi){return Math.max(lo,Math.min(hi,x));}
    private static Call classify(double x,double error,double left,double right){
        if(x-error>=left && x+error<=right)return Call.STRIKE;
        if(x+error<left || x-error>right)return Call.BALL;
        return Call.UNCERTAIN;
    }
    private static double median(double[] values,int count) {
        double[] copy=Arrays.copyOf(values,count);
        Arrays.sort(copy);
        return count%2==0?(copy[count/2-1]+copy[count/2])*.5:copy[count/2];
    }
    private static final class Lateral {
        final double x,uncertainty;
        Lateral(double x,double uncertainty){this.x=x;this.uncertainty=uncertainty;}
    }
    /** Weighted polynomial in normalized screen height. Returns null for a degenerate fit. */
    private static double[] polynomial(double[] u,double[] x,double[] w,int degree,int skip) {
        int d=degree+1;
        double[][] m=new double[d][d+1];
        for(int i=0;i<u.length;i++){
            if(i==skip)continue;
            double[] powers={1,u[i],u[i]*u[i],u[i]*u[i]*u[i],sq(sq(u[i]))};
            for(int r=0;r<d;r++){
                for(int c=0;c<d;c++)m[r][c]+=w[i]*powers[r+c];
                m[r][d]+=w[i]*x[i]*powers[r];
            }
        }
        for(int c=0;c<d;c++){
            int pivot=c;
            for(int r=c+1;r<d;r++)if(Math.abs(m[r][c])>Math.abs(m[pivot][c]))pivot=r;
            if(Math.abs(m[pivot][c])<1e-7)return null;
            double[] tmp=m[c];m[c]=m[pivot];m[pivot]=tmp;
            double divisor=m[c][c];
            for(int j=c;j<=d;j++)m[c][j]/=divisor;
            for(int r=0;r<d;r++)if(r!=c){
                double factor=m[r][c];
                for(int j=c;j<=d;j++)m[r][j]-=factor*m[c][j];
            }
        }
        double[] result=new double[d];
        for(int i=0;i<d;i++)result[i]=m[i][d];
        return result;
    }
    private static double evaluate(double[] b,double u) {
        return b[0]+b[1]*u+(b.length>2?b[2]*u*u:0);
    }
    /** Use curvature only when it improves held-out observations on this pitch. */
    private static double[] curvature(double[] u,double[] x,double[] weights,double distance) {
        int n=u.length;
        if(n<6)return null;
        double span=Math.abs(u[0]);
        if(span<25 || distance>span*1.5)return null;
        double[] normalized=new double[n];
        for(int i=0;i<n;i++)normalized[i]=u[i]/span;
        double linearError=0,curveError=0;
        for(int i=0;i<n;i++){
            double[] l=polynomial(normalized,x,weights,1,i);
            double[] c=polynomial(normalized,x,weights,2,i);
            if(l==null||c==null)return null;
            linearError+=weights[i]*Math.min(64,sq(x[i]-evaluate(l,normalized[i])));
            curveError+=weights[i]*Math.min(64,sq(x[i]-evaluate(c,normalized[i])));
        }
        if(curveError+1>=linearError*.72)return null;
        double[] fit=polynomial(normalized,x,weights,2,-1);
        if(fit==null || Math.abs(fit[2])>20)return null;
        double z=distance/span;
        double predicted=evaluate(fit,z);
        if(!Double.isFinite(predicted))return null;
        return new double[]{predicted,Math.sqrt(curveError/n)};
    }
    /** Fits screen height against the actual timestamps of this pitch only.
     * Velocity is in grid units per 100 ms. A quadratic is used only when
     * the observations support it and motion remains forward to the target.
     */
    private static final class VerticalFit {
        final double[] b;
        final double loss;
        VerticalFit(double[] b,double loss){this.b=b;this.loss=loss;}
    }
    private static VerticalFit verticalFit(double[] u,double[] y,double[] base,int degree) {
        int n=u.length;
        double[] weights=Arrays.copyOf(base,n),errors=new double[n],b=null;
        if(degree==1) {
            b=RobustLineFit.fit(u,y,base);
            if(b==null)return null;
        }
        for(int iteration=0;iteration<3;iteration++){
            if(iteration>0 || b==null)b=polynomial(u,y,weights,degree,-1);
            if(b==null)return null;
            for(int i=0;i<n;i++)errors[i]=Math.abs(y[i]-evaluate(b,u[i]));
            double scale=Math.max(1.5,1.4826*median(errors,n));
            for(int i=0;i<n;i++)weights[i]=base[i]*Math.min(1,1.5*scale/Math.max(1e-6,errors[i]));
        }
        b=polynomial(u,y,weights,degree,-1);
        if(b==null)return null;
        double loss=0,sw=0;
        for(int i=0;i<n;i++){
            loss+=base[i]*Math.min(64,sq(y[i]-evaluate(b,u[i])));
            sw+=base[i];
        }
        return new VerticalFit(b,loss/Math.max(sw,1e-6));
    }
    /** Compare the two models on the newest two held-out observations. */
    private static boolean linearWinsValidation(double[] time,double[] y,double[] weights) {
        int n=time.length,train=n-2;
        if(train<4)return false;
        double[] t=Arrays.copyOf(time,train),h=Arrays.copyOf(y,train),w=Arrays.copyOf(weights,train);
        double[] line=polynomial(t,h,w,1,-1),curve=polynomial(t,h,w,2,-1);
        if(line==null || curve==null)return false;
        double el=0,ec=0;
        for(int i=train;i<n;i++){
            el+=Math.min(64,sq(evaluate(line,time[i])-y[i]));
            ec+=Math.min(64,sq(evaluate(curve,time[i])-y[i]));
        }
        return el+0.5<ec*.50;
    }
    private static boolean forwardFit(VerticalFit fit,double firstU,double target) {
        if(fit==null)return false;
        double pos=fit.b[0],v=fit.b[1],q=fit.b.length>2?fit.b[2]:0;
        if(!Double.isFinite(pos)||!Double.isFinite(v)||!Double.isFinite(q)
            ||v<8||v>350||Math.abs(q)>100||v+2*q*firstU<8)return false;
        double d=target-pos,disc=v*v+4*q*d;
        if(d<=0||disc<=0)return false;
        double eta=2*d/(v+Math.sqrt(disc));
        return Double.isFinite(eta)&&eta>0&&eta<=2.6&&v+2*q*eta>=8;
    }
    /** Robust x(y) fit. Keeps the vertical arrival-time calculation independent. */
    private static Lateral lateral(ArrayList<Point> a,double target,double travel,long now) {
        int n=a.size();
        double origin=a.get(n-1).y;
        double[] w=new double[n],u=new double[n],x=new double[n],scratch=new double[n];
        for(int i=0;i<n;i++){
            Point p=a.get(i);
            u[i]=p.y-origin;x[i]=p.x;
            w[i]=(.30+.70*clamp(p.score,0,1))*Math.exp((p.t-now)/100.0*.65);
        }
        // Median pair slopes provide a starting point resistant to a single bad center.
        double[] slopes=new double[n*(n-1)/2];int k=0;
        for(int i=0;i<n;i++)for(int j=i+1;j<n;j++)
            if(Math.abs(u[j]-u[i])>=3)slopes[k++]=(x[j]-x[i])/(u[j]-u[i]);
        if(k==0)return null;
        double slope=median(slopes,k);
        for(int i=0;i<n;i++)scratch[i]=x[i]-slope*u[i];
        double intercept=median(scratch,n),scale=1.7;
        double sw=0,mu=0,mx=0,spread=0,sse=0;
        double[] robust=new double[n];
        // Huber reweighting limits the influence of a displaced observation.
        for(int iteration=0;iteration<3;iteration++){
            for(int i=0;i<n;i++)scratch[i]=Math.abs(x[i]-intercept-slope*u[i]);
            scale=Math.max(1.7,1.4826*median(scratch,n));
            sw=0;mu=0;mx=0;
            for(int i=0;i<n;i++){
                double residual=Math.abs(x[i]-intercept-slope*u[i]);
                robust[i]=w[i]*Math.min(1,1.5*scale/Math.max(1e-6,residual));
                sw+=robust[i];mu+=robust[i]*u[i];mx+=robust[i]*x[i];
            }
            mu/=sw;mx/=sw;spread=0;double cov=0;
            for(int i=0;i<n;i++){
                spread+=robust[i]*sq(u[i]-mu);
                cov+=robust[i]*(u[i]-mu)*(x[i]-mx);
            }
            if(spread<1e-4)return null;
            slope=cov/spread;intercept=mx-slope*mu;
        }
        if(Math.abs(slope)>2.0)return null;
        double maxErr=0;
        for(int i=0;i<n;i++){
            double e=x[i]-intercept-slope*u[i];
            sse+=robust[i]*e*e;maxErr=Math.max(maxErr,Math.abs(e));
        }
        // A very large mismatch can indicate an identity switch.
        if(maxErr>Math.max(12,travel*.45))return null;
        double distance=target-origin;
        double prediction=intercept+slope*distance;
        double curveDisagreement=0;
        double[] curve=curvature(u,x,robust,distance);
        if(curve!=null){
            double delta=curve[0]-prediction;
            double limit=12+Math.abs(distance)*.15;
            if(Math.abs(delta)<=limit){
                prediction+=delta*.65;
                curveDisagreement=Math.abs(delta)*.35;
            }
        }
        double sigma=Math.max(scale,Math.sqrt(sse/sw));
        double uncertainty=2.2+sigma*Math.sqrt(1+sq(distance-mu)*sw/spread)/Math.sqrt(n)
            +Math.abs(distance)*.025;
        // Extrapolation beyond the observed span is less certain.
        uncertainty+=Math.max(0,distance-Math.abs(u[0]))*.025+curveDisagreement;
        return new Lateral(prediction,clamp(uncertainty,3,60));
    }
    /** Advisory early estimate. Its probability is model-based and uncalibrated.
     * It does not authorize a gesture before the full forecast passes the deadline checks.
     */
    public static final class Preview {
        public final long observedAtMs, crossingMs;
        public final double crossingX, sigmaX, strikeProbability;
        public final int samples;
        Preview(long observedAtMs,long crossingMs,double crossingX,double sigmaX,double probability,int samples){
            this.observedAtMs=observedAtMs;this.crossingMs=crossingMs;this.crossingX=crossingX;
            this.sigmaX=sigmaX;this.strikeProbability=probability;this.samples=samples;
        }
    }
    private static double normalCdf(double z){
        // Stable approximation to the standard normal CDF.
        double a=Math.abs(z),t=1/(1+.2316419*a);
        double tail=.3989422804*Math.exp(-a*a/2)*t*
            (.319381530+t*(-.356563782+t*(1.781477937+t*(-1.821255978+t*1.330274429))));
        return z>=0?1-tail:tail;
    }
    public Preview preview(long now,double left,double right,double target){
        if(lastSeen!=now || points.size()<3 || observedCrossing!=null ||
           !Double.isFinite(left) || !Double.isFinite(right) || left>=right || !Double.isFinite(target))return null;
        Point first=points.peekFirst(),last=points.peekLast();
        double span=last.t-first.t,travel=last.y-first.y;
        if(span<12 || travel<3 || last.y>=target)return null;
        double sw=0,mt=0,my=0,mx=0;
        for(Point p:points){
            double w=clamp(p.score,.2,1);
            sw+=w;mt+=w*(p.t-now);my+=w*p.y;mx+=w*p.x;
        }
        mt/=sw;my/=sw;mx/=sw;
        double tt=0,ty=0,yy=0,yx=0;
        for(Point p:points){
            double w=clamp(p.score,.2,1),dt=(p.t-now)-mt,dy=p.y-my;
            tt+=w*dt*dt;ty+=w*dt*dy;yy+=w*dy*dy;yx+=w*dy*(p.x-mx);
        }
        if(tt<1 || yy<1)return null;
        double vy=ty/tt,slope=yx/yy;
        if(vy<.04 || vy>3.5 || Math.abs(slope)>2)return null;
        double eta=(target-(my-vy*mt))/vy;
        if(!Double.isFinite(eta) || eta<=0 || eta>500)return null;
        double cx=mx+slope*(target-my),residual=0;
        for(Point p:points){
            double e=p.x-(mx+slope*(p.y-my));
            residual+=clamp(p.score,.2,1)*e*e;
        }
        // Extrapolation grows more uncertain when the observed flight is short.
        double sigma=Math.max(4,Math.sqrt(residual/sw)+
            Math.max(0,target-last.y)*(.10+.12/Math.max(1,travel/8)));
        double probability=clamp(normalCdf((right-cx)/sigma)-normalCdf((left-cx)/sigma),0,1);
        if(!Double.isFinite(cx) || !Double.isFinite(probability))return null;
        return new Preview(now,now+Math.round(eta),cx,sigma,probability,points.size());
    }
    /** Conservative early fallback using only measured samples of the current release.
     * It is called only if the full fit has not produced a forecast. */
    /** A late speed-up can look like an outlier after an irregular cadence.
     * Require four genuine samples, stable earlier motion and a coherent
     * displacement direction before using this alternative early estimate. */
    private static double irregularAcceleration(Point a,Point b,Point c,Point d,double target){
        long t0=b.t-a.t,t1=c.t-b.t,t2=d.t-c.t;
        if(t0<30||t1<30||t2<30||t0>110||t1>110||t2>110||
            Math.max(t1,t2)<70||d.score<.60||d.y>=target)return Double.NaN;
        double v0=(b.y-a.y)/t0,v1=(c.y-b.y)/t1,v2=(d.y-c.y)/t2;
        if(v0<.05||v1<.05||v2<.14||v2>2.5||v1/v0<.55||v1/v0>1.8||
            v2/v1<1.3||v2/v1>3.8||c.y-a.y<9)return Double.NaN;
        double dx0=c.x-a.x,dy0=c.y-a.y,dx1=d.x-c.x,dy1=d.y-c.y;
        double cos=(dx0*dx1+dy0*dy1)/Math.max(1e-6,Math.hypot(dx0,dy0)*Math.hypot(dx1,dy1));
        if(cos<.90 || Math.abs(dx0/dy0-dx1/dy1)>.40)return Double.NaN;
        double accel=2*(v2-v1)/(t1+t2);
        if(accel<.0008||accel>.025)return Double.NaN;
        double v=v2+accel*t2*.5,dist=target-d.y;
        double eta=2*dist/(v+Math.sqrt(v*v+2*accel*dist));
        return Double.isFinite(eta)&&eta>=8&&eta<=150&&dist<=(d.y-a.y)*1.75?eta:Double.NaN;
    }
    public Forecast earlyFallback(long now,double left,double right,double target) {
        if(now!=lastSeen || points.size()<3 || observedCrossing!=null ||
           !Double.isFinite(left)||!Double.isFinite(right)||left>=right||!Double.isFinite(target))return null;
        ArrayList<Point> p=new ArrayList<>(points);
        int n=p.size();
        Point first=p.get(0),last=p.get(n-1);
        double span=now-first.t,travel=last.y-first.y,remaining=target-last.y;
        if(span<25||span>210||travel<10||last.score<.40||remaining<=0||remaining>travel*1.75)return null;
        double[] t=new double[n],ys=new double[n],w=new double[n];
        for(int i=0;i<n;i++){
            Point q=p.get(i);t[i]=(q.t-now)/100.0;ys[i]=q.y;
            w[i]=clamp(q.score,.2,1);
            if(i>0 && (q.y<=p.get(i-1).y || q.t-p.get(i-1).t<8))return null;
        }
        VerticalFit fit=verticalFit(t,ys,w,1);
        double residual=fit==null?Double.POSITIVE_INFINITY:Math.sqrt(fit.loss);
        double[] prior=polynomial(t,ys,w,1,n-1);
        boolean linear=fit!=null&&fit.b[1]>=12&&fit.b[1]<=300&&residual<=Math.min(3,travel*.08)&&
            Math.abs(fit.b[0]-last.y)<=3&&prior!=null&&
            Math.abs(evaluate(prior,0)-last.y)<=Math.max(2.5,travel*.12);
        double eta=linear?100*(target-fit.b[0])/fit.b[1]:Double.NaN;
        double v=linear?fit.b[1]:0;
        boolean accelerated=false;
        if((!Double.isFinite(eta)||eta<5||eta>160)&&n>=4){
            eta=irregularAcceleration(p.get(n-4),p.get(n-3),p.get(n-2),last,target);
            Point prev=p.get(n-2);
            v=100*(last.y-prev.y)/(last.t-prev.t);
            residual=4;accelerated=true;
        }
        if(!Double.isFinite(eta)||eta<5||eta>160)return null;
        Lateral side=lateral(p,target,travel,now);
        if(side==null)return null;
        // Early extrapolation carries extra uncertainty at the plate.
        double uncertainty=clamp(side.uncertainty+remaining*.08+residual+(accelerated?3:0),3,60);
        Call call=classify(side.x,uncertainty,left,right);
        return new Forecast(pitchId,first.t,now,now+Math.round(eta),target,side.x,
            uncertainty,eta,residual,v/100,0,n,call,false,side.x>=left&&side.x<=right,
            clamp(normalCdf((right-side.x)/uncertainty)-normalCdf((left-side.x)/uncertainty),0,1));
    }
    public Forecast observe(long t,double x,double y,double score,double left,double right,double targetY){
        return observe(t,x,y,score,left,right,targetY,null);
    }
    public Forecast observe(long t,double x,double y,double score,double left,double right,double targetY,BallStreak.Shape shape){
        if(!Double.isFinite(x)||!Double.isFinite(y)||!Double.isFinite(score)
            || x<0||x>152||y<0||y>275||score<.20||!Double.isFinite(targetY)
            || !Double.isFinite(left)||!Double.isFinite(right)||left>=right
            || targetY<=0||targetY>275) {missing(t);return null;}
        if(lastSeen>=0 && t<=lastSeen)return null;
        if(lastSeen<0 || t-lastSeen>NEW_PITCH_GAP){pitchId++;points.clear();observedCrossing=null;motionFilter.reset();}
        else if(t-lastSeen>MAX_GAP){points.clear();observedCrossing=null;motionFilter.reset();}
        Point prev=points.peekLast();
        if(prev!=null){
            double dt=t-prev.t,dx=x-prev.x,dy=y-prev.y;
            if(dy< -5 || Math.hypot(dx,dy)>3.6*dt+10 || Math.abs(dx)>1.9*dt+8){
                points.clear();observedCrossing=null;motionFilter.reset();prev=null;
            }
        }
        // A single misplaced center must not be interpreted as a speed change.
        // Keep the prior observations so the next real frame can recover.
        if(prev!=null && points.size()>=3 && t-prev.t<=70){
            var it=points.descendingIterator();
            it.next();
            Point prior=it.next();
            double dt=prev.t-prior.t;
            if(dt>=8 && prev.y>prior.y){
                double step=(prev.y-prior.y)*(t-prev.t)/dt;
                double expected=prev.y+step;
                if(Math.abs(y-expected)>Math.max(7,Math.abs(step)*.65)){
                    boolean supported=shape!=null && shape.agrees(x-prev.x,y-prev.y) &&
                        y>expected && y<targetY && y-prev.y<=Math.max(12,step*2.8);
                    if(!supported && points.size()>=3){
                        Point older=it.next();
                        supported=Double.isFinite(irregularAcceleration(older,prior,prev,
                            new Point(t,x,y,score,shape),targetY));
                    }
                    if(!supported)return null;
                    // Keep recent points; the robust fit still tests residuals below.
                }
            }
        }
        lastSeen=t;
        motionFilter.observe(t,x,y,score);
        points.addLast(new Point(t,x,y,score,shape));
        while(points.size()>MAX_POINTS || t-points.peekFirst().t>WINDOW)points.removeFirst();
        if(observedCrossing!=null && Math.abs(observedCrossing.targetY-targetY)>.001)observedCrossing=null;
        if(y>=targetY){
            // Crossing already observed: retain the estimate for display only, never schedule a late tap.
            if(prev!=null && prev.y<targetY && y>prev.y && points.size()>=3){
                double f=(targetY-prev.y)/(y-prev.y);
                double cx=prev.x+f*(x-prev.x);
                double e=3+Math.abs(x-prev.x)*.08;
                long cross=prev.t+Math.round(f*(t-prev.t));
                observedCrossing=new Forecast(pitchId,points.peekFirst().t,t,cross,targetY,cx,e,0,0,
                    (y-prev.y)/(t-prev.t),0,points.size(),classify(cx,e,left,right),true);
            }
            return observedCrossing;
        }
        if(observedCrossing!=null){return null;}
        if(points.size()<3)return null;
        ArrayList<Point> a=new ArrayList<>(points);
        Point first=a.get(0), last=a.get(a.size()-1);
        double travel=last.y-first.y,span=last.t-first.t;
        if(span<25 || travel<8 || score<.23)return null;
        // Refit on every observation using real frame intervals. Pitch names
        // and displayed speed are deliberately not used as timing constants.
        int n=a.size();
        double[] times=new double[n],heights=new double[n],weights=new double[n];
        double scoreSum=0;
        for(int i=0;i<n;i++){
            Point p=a.get(i);
            times[i]=(p.t-t)/100.0;heights[i]=p.y;
            weights[i]=(.30+.70*clamp(p.score,0,1))*Math.exp(times[i]*.65);
            scoreSum+=p.score;
        }
        if(scoreSum/n<.40)return null;
        VerticalFit line=verticalFit(times,heights,weights,1);
        VerticalFit fit=line;
        // Permit acceleration or deceleration only with a material improvement.
        if(n>=5 && span>=45 && line!=null){
            VerticalFit curve=verticalFit(times,heights,weights,2);
            if(forwardFit(curve,times[0],targetY) && curve.loss+0.5<line.loss*.70)fit=curve;
        }
        if(!forwardFit(fit,times[0],targetY))return null;
        double pos=fit.b[0],v=fit.b[1],q=fit.b.length>2?fit.b[2]:0;
        // A displaced newest measurement is not a reliable firing signal.
        if(Math.abs(pos-y)>Math.max(5,travel*.15))return null;
        double err=Math.sqrt(fit.loss);
        if(err>Math.max(3,travel*.10))return null;
        double distance=targetY-pos;
        double eta=100*2*distance/(v+Math.sqrt(v*v+4*q*distance));
        // A two-frame holdout can warn about an unstable quadratic. Limit
        // any correction to 4 ms because both models share the same samples.
        if(fit!=line && n>=6 && linearWinsValidation(times,heights,weights) &&
            forwardFit(line,times[0],targetY)){
            double linearEta=100*(targetY-line.b[0])/line.b[1];
            eta+=clamp(linearEta-eta,-4,4);
        }
        if(n>=3 && y<targetY){
            Point p0=a.get(n-3),p1=a.get(n-2),p2=a.get(n-1);
            double local=ApproachTiming.acceleratedEta(p0.t,p0.y,p1.t,p1.y,p2.t,p2.y,targetY);
            boolean aligned=shape!=null && shape.agrees(p2.x-p1.x,p2.y-p1.y);
            // Reject contradictory streaks before granting a stronger acceleration correction.
            boolean contradictory=p1.shape!=null && p1.shape.length>=p1.shape.width*1.65 &&
                !p1.shape.agrees(p1.x-p0.x,p1.y-p0.y);
            eta=ApproachTiming.blend(eta,local,aligned&&!contradictory);
            if(n>=3 && shape!=null){
                long[] st=new long[n]; double[] sy=new double[n]; BallStreak.Shape[] ss=new BallStreak.Shape[n];
                for(int i=0;i<n;i++){Point p=a.get(i);st[i]=p.t;sy[i]=p.y;ss[i]=p.shape;}
                eta=ApproachTiming.fuseSize(eta,ApproachTiming.sizeEta(st,sy,ss,targetY));
            }
        }
        // Fuse a Kalman time candidate only if it agrees with the robust
        // regression. Shared measurements are not independent evidence.
        double kEta=motionFilter.arrival(targetY);
        if(Double.isFinite(kEta) && Math.abs(kEta-eta)<=Math.min(30,eta*.25))
            eta+=clamp((kEta-eta)*.20,-5,5);
        Lateral lateral=lateral(a,targetY,travel,t);
        if(lateral==null)return null;
        Lateral kalman=motionFilter.crossing(targetY,eta);
        if(kalman!=null){
            double delta=kalman.x-lateral.x;
            if(Math.abs(delta)<=Math.max(12,lateral.uncertainty*2.5)){
                double weight=clamp(sq(lateral.uncertainty)/
                    (sq(lateral.uncertainty)+sq(kalman.uncertainty)),.10,.55);
                double blended=lateral.x+weight*delta;
                // The two estimates share observations, so retain a conservative error margin.
                double uncertainty=Math.max(3,lateral.uncertainty*(1-weight)
                    +weight*kalman.uncertainty+Math.abs(delta)*weight*(1-weight));
                lateral=new Lateral(blended,clamp(uncertainty,3,60));
            } else {
                lateral=new Lateral(lateral.x,clamp(lateral.uncertainty+Math.abs(delta)*.35,3,60));
            }
        }
        return new Forecast(pitchId,first.t,t,t+Math.round(eta),targetY,lateral.x,lateral.uncertainty,eta,err,
            v/100,q/5000,a.size(),classify(lateral.x,lateral.uncertainty,left,right),false,
            lateral.x>=left && lateral.x<=right,
            clamp(normalCdf((right-lateral.x)/lateral.uncertainty) -
                  normalCdf((left-lateral.x)/lateral.uncertainty),0,1));
    }
}

