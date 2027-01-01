package com.example.linetracker;
import java.nio.file.*;
import java.util.*;
/** Replay the single logged selected candidate, not the detector's full candidate set.
 * Same assumed zone and score for both versions. No claim of true ball recognition. */
public final class ReleaseCandidateReplay {
 public static void main(String[] args)throws Exception {
  GameStrikeZoneDetector.Zone zone=new GameStrikeZoneDetector.Zone(29,85,124,225,70);
  ReleaseBallTracker track=new ReleaseBallTracker();
  PitchForecastModel forecast=new PitchForecastModel();
  long id=-1;int candidates=0,confirmed=0,forecasts=0,eligible=0;Set<Long> ids=new HashSet<>();
  for(String line:Files.readAllLines(Path.of(args[0]))){
   String[] a=line.split("\t",-1);
   long t=Long.parseLong(a[1]);
   if(a[4].equals("1")){track.reset();forecast.reset();id=-1;continue;}
   List<BallTrackletSelector.Observation> p=List.of();
   if(!a[2].isEmpty()){
    int x=(int)Math.round(Double.parseDouble(a[2])),y=(int)Math.round(Double.parseDouble(a[3]));
    p=List.of(new BallTrackletSelector.Observation(t,x,y,.75));candidates++;
   }
   var r=track.select(p,zone,t);
   if(r==null){forecast.missing(t);continue;}
   confirmed++;ids.add(r.id);
   if(id!=r.id){forecast.reset();id=r.id;}
   PitchForecastModel.Forecast f=null;
   for(var v:r.points)if(v.time>forecast.latestObservedMs())
    f=forecast.observe(v.time,v.x,v.y,v.score,zone.left,zone.right,Double.parseDouble(a[5]));
   if(f==null)f=forecast.earlyFallback(t,zone.left,zone.right,Double.parseDouble(a[5]));
   if(f!=null&&!f.crossed){forecasts++;var action=SwingDeadline.decide(f,t+20,70);
    if(action==SwingDeadline.Action.WAIT||action==SwingDeadline.Action.FIRE)eligible++;
   }
  }
  System.out.printf("candidates=%d confirmed_frames=%d confirmed_paths=%d forecast_frames=%d eligible_frames_20ms=%d%n",
    candidates,confirmed,ids.size(),forecasts,eligible);
 }
}
