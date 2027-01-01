package com.example.linetracker;
import java.util.*;
public class TimingOracle {
 public static void main(String[] args) {
  for(var sc:AdaptiveFlightSimulation.SCENARIOS){
   Random r=new Random(9304721);int n=1000,strikes=0,one=0,two=0,three=0,tracked=0,strict=0;
   for(int i=0;i<n;i++){
    var p=AdaptiveFlightSimulation.generate(r,sc,i+1000);if(!p.strike)continue;strikes++;
    int count=0;var tr=new TemporalBallTracker();boolean ok=false;
    for(var f:p.frames){
     if(f.ready > p.crossing-p.delay+20)break;
     if(f.trueX!=-999){count++; if(count==1)one++;if(count==2)two++;if(count==3)three++;}
     var t=tr.update(f.samples,AdaptiveFlightSimulation.Z,f.t);
     if(t!=null && f.trueX!=-999){var z=t.samples.get(t.samples.size()-1).point;if(Math.hypot(z.x-f.trueX,z.y-f.trueY)<=2)ok=true;}
    }
    if(ok)tracked++;
    // Count true 2-frame evidence before the nominal dispatch, not including late window.
    int c=0;for(var f:p.frames)if(f.ready<=p.crossing-p.delay&&f.trueX!=-999)c++;if(c>=2)strict++;
   }
   System.out.printf("%s strikes=%d oracle1=%d oracle2=%d oracle3=%d tracked=%d strictly2=%d%n",sc.name(),strikes,one,two,three,tracked,strict);
  }
 }
}
