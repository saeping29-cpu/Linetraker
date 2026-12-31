package com.example.linetracker;
import java.nio.file.*;
import java.util.*;
public final class VideoTimingEval {
 static class Row {
  int i; long t; double x,y,target;boolean visible,cut; BallStreak.Shape shape;
 }
 public static void main(String[] args)throws Exception{
  List<Row> rows=new ArrayList<>();
  BallStreak streak=new BallStreak();
  int images=0,shapes=0;
  for(String s:Files.readAllLines(Path.of(args[0]))){
   String[] a=s.split("\t",-1);
   Row r=new Row();r.i=Integer.parseInt(a[0]);r.t=Long.parseLong(a[1]);r.visible=!a[2].isEmpty();r.cut=a[4].equals("1");r.target=Double.parseDouble(a[5]);
   if(r.visible){
    r.x=Double.parseDouble(a[2]);r.y=Double.parseDouble(a[3]);
    if(!a[6].isEmpty()&&Files.exists(Path.of(a[6]))){
     images++;byte[] b=Files.readAllBytes(Path.of(a[6]));float[] g=new float[b.length];for(int i=0;i<b.length;i++)g[i]=b[i]&255;
     r.shape=streak.measure(g,152,275,(int)Math.round(r.x),(int)Math.round(r.y));if(r.shape!=null)shapes++;
    }
   }
   rows.add(r);
  }
  System.err.printf("images=%d shapes=%d%n",images,shapes);
  // Logs do not contain confidence. Give both versions the same fixed input.
  // Also repeat timing-only CPU path after warm-up; excludes decode and detector.
  ArrayList<Long> benchmark=new ArrayList<>();
  for(int iteration=0;iteration<12;iteration++){
   PitchForecastModel f=new PitchForecastModel();
   for(Row r:rows){
    if(r.cut){f.reset();continue;}
    if(!r.visible){f.missing(r.t);continue;}
    long start=System.nanoTime();
    var p=f.observe(r.t,r.x,r.y,.75,28.5,123.5,r.target,r.shape);
    if(p==null) p=f.earlyFallback(r.t,28.5,123.5,r.target);
    long elapsed=System.nanoTime()-start;if(iteration>=4)benchmark.add(elapsed);
    if(iteration==0 && p!=null && !p.crossed && Double.isFinite(p.etaMs))
     System.out.printf(Locale.ROOT,"%d\t%d\t%d\t%.4f\t%.4f\t%s\t%d\t%d\t%s\t%s\t%s%n",r.i,r.t,p.firstMs,p.etaMs,p.crossingX,p.call,p.pitchId,p.crossingMs,SwingDeadline.decide(p,r.t+8,70),SwingDeadline.decide(p,r.t+20,70),SwingDeadline.decide(p,r.t+40,70));
   }
  }
  Collections.sort(benchmark);
  System.err.printf(Locale.ROOT,"forecast-only median=%.3fms p95=%.3fms samples=%d%n",benchmark.get(benchmark.size()/2)/1e6,benchmark.get((int)(.95*benchmark.size()))/1e6,benchmark.size());
 }
}
