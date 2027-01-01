package com.example.linetracker;

import java.util.*;

/** Online local regression of measured line-crossing ETA, including early
 * two-observation histories. Examples enter only after a later measured crossing.
 * No game-engine data, synthetic weights, or future coordinates enter inference. */
public final class CausalPitchMemory {
    static final int LIMIT=1400, K=40, D=6;
    private final ArrayDeque<Example> examples=new ArrayDeque<>();
    private final ArrayList<Pending> pending=new ArrayList<>();
    private long pitchId=-1,lastAt=-1,serial=0;
    private double lastTarget=Double.NaN;
    private BallTrackletSelector.Observation previous;
    static final class Pending {
        final long time;final double[] f;
        Pending(long t,double[] f){time=t;this.f=f;}
    }
    static final class Example {
        final long id;final double[] f;final double eta;
        Example(long id,double[] f,double eta){this.id=id;this.f=f;this.eta=eta;}
    }
    public static final class Estimate {
        public final double eta,uncertainty;
        public final int neighbors;
        Estimate(double eta,double uncertainty,int neighbors){this.eta=eta;this.uncertainty=uncertainty;this.neighbors=neighbors;}
    }
    public int size(){return examples.size();}
    public void clear(){examples.clear();resetPitch();}
    /** Bounded numeric data only. No captured images or game account data. */
    public String snapshot(){
        StringBuilder b=new StringBuilder("CPM1\n");
        for(var e:examples){
            b.append(e.id).append(' ').append(e.eta);
            for(double x:e.f)b.append(' ').append(x);
            b.append('\n');
        }
        return b.toString();
    }
    public boolean restore(String encoded){
        if(encoded==null||encoded.length()>450000||!encoded.startsWith("CPM1\n"))return false;
        ArrayDeque<Example> loaded=new ArrayDeque<>();long max=0;
        try{
            for(String row:encoded.substring(5).split("\n")){
                if(row.isEmpty())continue;
                String[] a=row.split(" ");if(a.length!=D+2||loaded.size()>=LIMIT)return false;
                long id=Long.parseLong(a[0]);double eta=Double.parseDouble(a[1]);
                if(id<0||id>1_000_000_000L||!Double.isFinite(eta)||eta<8||eta>260)return false;
                double[] f=new double[D];
                for(int i=0;i<D;i++){f[i]=Double.parseDouble(a[i+2]);if(!Double.isFinite(f[i])||Math.abs(f[i])>20)return false;}
                loaded.add(new Example(id,f,eta));max=Math.max(max,id);
            }
        }catch(NumberFormatException e){return false;}
        examples.clear();examples.addAll(loaded);serial=Math.max(serial,max+1);resetPitch();return true;
    }
    public void resetPitch(){serial++;pitchId=lastAt=-1;pending.clear();previous=null;lastTarget=Double.NaN;}
    private static double clamp(double x,double a,double b){return Math.max(a,Math.min(b,x));}
    static double[] features(TemporalBallTracker.Track track,double top,double target){
        var l=track.samples;int n=l.size();if(n<2)return null;
        var a=l.get(n-2).point;var b=l.get(n-1).point;var first=l.get(0).point;
        double dt=b.time-a.time,span=b.time-first.time;
        if(dt<9||span<12||b.y>=target||b.y-first.y<2)return null;
        double speed=(b.y-a.y)/dt,avg=(b.y-first.y)/span;
        if(speed<.035||speed>3||avg<.025)return null;
        double ratio=n>=3?clamp(Math.log((speed+.05)/(avg+.05)),-.9,1):0;
        double d=(target-b.y)/Math.max(45,target-top);
        return new double[]{d*2.0,Math.log(speed+.08)*.9,Math.log(avg+.08)*.65,
            ratio*.8,(first.y-top)/30,Math.min(1.6,span/110)*.8};
    }
    public Estimate estimate(TemporalBallTracker.Track track,double top,double target){
        double[] f=features(track,top,target);if(f==null||examples.size()<24)return null;
        double[] dist=new double[K];Example[] near=new Example[K];Arrays.fill(dist,Double.POSITIVE_INFINITY);
        for(Example e:examples){
            double d=0;for(int j=0;j<D;j++){double q=f[j]-e.f[j];d+=q*q;}
            if(d>=dist[K-1])continue;
            int i=K-1;while(i>0&&d<dist[i-1]){dist[i]=dist[i-1];near[i]=near[i-1];i--;}
            dist[i]=d;near[i]=e;
        }
        if(near[7]==null||dist[7]>.75)return null;
        double sw=0,sy=0;int n=0;Set<Long> distinct=new HashSet<>();
        double[][] mat=new double[D+1][D+2];
        for(int i=0;i<K;i++){
            if(near[i]==null||dist[i]>.95)break;
            Example e=near[i];double w=1/(.06+dist[i]);
            distinct.add(e.id);n++;sw+=w;sy+=w*e.eta;
            double[] x=new double[D+1];x[0]=1;
            for(int j=0;j<D;j++)x[j+1]=e.f[j]-f[j];
            for(int j=0;j<=D;j++){for(int k=0;k<=D;k++)mat[j][k]+=w*x[j]*x[k];mat[j][D+1]+=w*x[j]*e.eta;}
        }
        if(n<8||distinct.size()<4||sw<=0)return null;
        for(int j=1;j<=D;j++)mat[j][j]+=sw*.020;
        double mean=sy/sw;
        double[] beta=solve(mat);
        double eta=beta==null?mean:clamp(beta[0],mean-25,mean+25);
        if(!Double.isFinite(eta)||eta<5||eta>250)return null;
        double variance=0;
        for(int i=0;i<n;i++){
            var e=near[i];double fitted=eta;
            if(beta!=null){fitted=beta[0];for(int j=0;j<D;j++)fitted+=beta[j+1]*(e.f[j]-f[j]);}
            variance+=(e.eta-fitted)*(e.eta-fitted)/(dist[i]+.06);
        }
        double sigma=Math.sqrt(variance/sw)+4+8*Math.sqrt(dist[7]);
        return new Estimate(eta,sigma,n);
    }
    private static double[] solve(double[][] a){
        int n=a.length;
        for(int i=0;i<n;i++){
            int k=i;for(int j=i+1;j<n;j++)if(Math.abs(a[j][i])>Math.abs(a[k][i]))k=j;
            if(Math.abs(a[k][i])<1e-8)return null;
            double[] row=a[k];a[k]=a[i];a[i]=row;
            double d=a[i][i];for(int j=i;j<=n;j++)a[i][j]/=d;
            for(int j=0;j<n;j++)if(j!=i){double f=a[j][i];for(int q=i;q<=n;q++)a[j][q]-=f*a[i][q];}
        }
        double[] x=new double[n];for(int i=0;i<n;i++)x[i]=a[i][n];return x;
    }
    public void observe(TemporalBallTracker.Track track,double top,double target){
        if(track==null)return;
        var p=track.samples.get(track.samples.size()-1).point;
        if(pitchId!=track.id||Math.abs(lastTarget-target)>3){
            resetPitch();pitchId=track.id;lastTarget=target;
        }
        if(p.time<=lastAt)return;
        if(previous!=null&&previous.y<target&&p.y>=target&&p.time-previous.time<=85
                &&previous.score>=.40&&p.score>=.40&&track.samples.size()>=3){
            double alpha=(target-previous.y)/(double)(p.y-previous.y);
            double crossing=previous.time+alpha*(p.time-previous.time);
            for(var item:pending){
                double eta=crossing-item.time;
                if(eta>=8&&eta<=260){examples.add(new Example(serial,item.f,eta));if(examples.size()>LIMIT)examples.removeFirst();}
            }
            pending.clear();
        }else if(p.y<target&&pending.size()<10){
            double[] f=features(track,top,target);
            if(f!=null)pending.add(new Pending(p.time,f));
        }
        lastAt=p.time;previous=p;
    }
}
