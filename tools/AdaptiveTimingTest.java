package com.example.linetracker;
import java.util.*;
public class AdaptiveTimingTest {
 static void check(boolean v,String s){if(!v)throw new AssertionError(s);}
 static BallTrackletSelector.Observation point(long t,int x,int y){return new BallTrackletSelector.Observation(t,x,y,.85);}
 public static void main(String[] args){
  var z=new GameStrikeZoneDetector.Zone(40,85,115,225,70);
  var r=new ReleaseBallTracker();
  for(int i=0;i<3;i++)r.select(List.of(point(1000+20*i,75+i,80+8*i)),z,1000+20*i);
  check(r.locked(),"measured release locked");
  r.select(List.of(),z,1120);
  var recovered=r.select(List.of(point(1145,82,138)),z,1145);
  check(recovered!=null && recovered.points.size()==4,"105ms gap recovery");
  check(r.select(List.of(point(1250,140,150)),z,1250)==null,"unrelated long-gap candidate rejected");
  r.select(List.of(),z,1280);check(!r.locked(),"expired");
  r.reset();r.select(List.of(point(2000,75,80)),z,2000);r.select(List.of(point(2020,76,88)),z,2020);
  check(r.select(List.of(point(2115,80,126)),z,2115)!=null,"strong two-point acquisition bridges 95ms");
  var model=new PitchForecastModel();
  model.observe(3000,75,100,.9,40,115,190);
  model.observe(3020,75,112,.9,40,115,190);
  var forecast=model.observe(3040,75,124,.9,40,115,190);
  check(SwingDeadline.canBridgeMeasured(forecast,3065,70,3060,75,136,75,124),
      "consistent actual point keeps prior deadline");
  check(!SwingDeadline.canBridgeMeasured(forecast,3065,70,3060,100,136,75,124),
      "contradictory measurement cancels");
  var irregular=new PitchForecastModel();
  irregular.observe(4000,75,112,.85,29,124,194);
  irregular.observe(4054,73,118,.85,29,124,194);
  irregular.observe(4147,71,127,.85,29,124,194);
  irregular.observe(4200,67,145,.85,29,124,194);
  var rapid=irregular.earlyFallback(4200,29,124,194);
  check(rapid!=null&&rapid.etaMs>=70&&rapid.etaMs<=105,"coherent irregular acceleration ETA");
  irregular.reset();
  irregular.observe(4000,75,112,.85,29,124,194);
  irregular.observe(4054,73,118,.85,29,124,194);
  irregular.observe(4147,71,127,.85,29,124,194);
  irregular.observe(4200,130,145,.85,29,124,194);
  check(irregular.earlyFallback(4200,29,124,194)==null,"inconsistent acceleration rejected");
  var learn=new SwingTimingModel.AdaptiveResponse();
  check(learn.effective(70,.9)==70,"initial delay");
  learn.rate(70,.9,1);check(learn.effective(70,.9)==74,"late moves input earlier");
  learn.rate(70,.9,-1);check(learn.effective(70,.9)==70,"early moves input later");
  learn.rate(70,.2,-1);check(learn.effective(70,.2)==66&&learn.effective(70,.9)==70,"separate speed buckets");
  for(int i=0;i<40;i++)learn.rate(70,.9,1);
  check(learn.effective(70,.9)==130&&learn.effective(100,.9)==150,"bounded corrections");
  learn.reset();check(learn.effective(70,.9)==70,"reset");
  var gate=new SwingTimingModel.FeedbackGate();
  gate.observe(-1,-1,-1,1000,0);
  check(gate.observe(1,1020,1090,1040,0)==0,"waiting");
  check(gate.observe(1,1020,1090,1280,3)==0,"single result not accepted");
  check(gate.observe(1,1020,1090,1310,3)==0,"gap loses clear evidence");
  gate.observe(1,1020,1090,1340,0);
  check(gate.observe(1,1020,1090,1370,3)==0&&gate.observe(1,1020,1090,1400,3)==3,"stable new result");
  check(gate.observe(1,1020,1090,1430,3)==0,"no duplicate");
  check(gate.observe(2,1440,1500,1470,3)==0&&gate.observe(2,1440,1500,1730,3)==0,"stale result rejected");
  byte[] a=new byte[864],b=new byte[864],c=new byte[864];
  Arrays.fill(b,(byte)100);Arrays.fill(c,(byte)200);
  var templates=new SwingTimingModel.FeedbackTemplates(a,b,c);
  check(templates.ready()&&templates.match(c)==3,"result templates");
  byte[] ambiguous=new byte[864];Arrays.fill(ambiguous,(byte)50);
  check(templates.match(ambiguous)==0,"ambiguous rejected");
  check(!new SwingTimingModel.FeedbackTemplates(a,a,c).ready(),"identical templates rejected");
  System.out.println("AdaptiveTimingTest PASS");
 }
}
