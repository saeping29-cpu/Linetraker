package com.example.linetracker;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Replay existing evaluation detections. Does not infer missing plate crossings or actual game hits. */
public final class PitchForecastReplay {
    private static final double LEFT=28.5,RIGHT=123.5,LINE=(.60-.24)/.51*275;
    public static void main(String[] args) throws Exception {
        if(args.length<1)throw new IllegalArgumentException("CSV file [processing-ms] [response-ms]");
        long delay=args.length>1?Long.parseLong(args[1]):8,lag=args.length>2?Long.parseLong(args[2]):70;
        List<String> rows=Files.readAllLines(Path.of(args[0]));
        PitchForecastModel forecast=new PitchForecastModel();
        SwingTimingModel baseline=new SwingTimingModel();
        String video="";
        long previousT=-1, firstNew=-1, firstOld=-1;
        double prevY=Double.NaN,prevX=Double.NaN;
        int observedCrossings=0;
        for(int i=1;i<rows.size();i++){
            String[] a=rows.get(i).split(",",-1);
            long t=Long.parseLong(a[2]);
            if(!a[0].equals(video)){video=a[0];forecast.reset();baseline.reset();previousT=-1;prevY=Double.NaN;firstNew=firstOld=-1;}
            if(!a[3].equals("1")){prevY=Double.NaN;firstNew=firstOld=-1;}
            if(a[9].isEmpty()){forecast.missing(t);baseline.missing(t);}
            else{
                double x=Double.parseDouble(a[9]),y=Double.parseDouble(a[10]),s=Double.parseDouble(a[11]);
                var old=baseline.observe(t,x,y,s,LEFT,RIGHT,LINE,lag);
                var f=forecast.observe(t,x,y,s,LEFT,RIGHT,LINE);
                if(old!=null && firstOld<0 && t+delay-old.dueMs<=18)firstOld=t+delay;
                if(f!=null && f.call==PitchForecastModel.Call.STRIKE && firstNew<0 &&
                   (SwingDeadline.decide(f,t+delay,lag)==SwingDeadline.Action.FIRE ||
                    SwingDeadline.decide(f,t+delay,lag)==SwingDeadline.Action.WAIT))firstNew=t+delay;
            }
            if(a[3].equals("1")&&!a[4].isEmpty()&&!a[5].isEmpty()){
                double x=Double.parseDouble(a[4]),y=Double.parseDouble(a[5]);
                if(Double.isFinite(prevY)&&prevY<LINE&&y>=LINE&&previousT>=0){
                    double f=(LINE-prevY)/(y-prevY),cx=prevX+f*(x-prevX);
                    long cross=previousT+Math.round(f*(t-previousT));
                    observedCrossings++;
                    System.out.printf("%s crossing=%d label_x=%.1f frame_gap=%dms baseline_first_lead=%s forecast_first_lead=%s%n",
                        video,cross,cx,t-previousT,firstOld<0?"none":Long.toString(cross-firstOld)+"ms",
                        firstNew<0?"none":Long.toString(cross-firstNew)+"ms");
                }
                prevY=y;prevX=x;previousT=t;
            }
        }
        System.out.println("Observed labeled line crossings: "+observedCrossings+"; leads only, not measured game hits.");
    }
}
