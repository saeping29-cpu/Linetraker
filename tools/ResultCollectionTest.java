package com.example.linetracker;
import java.util.Arrays;
public final class ResultCollectionTest {
 static void check(boolean b,String m){if(!b)throw new AssertionError(m);}
 public static void main(String[] args){
  byte[] b=new byte[ResultTemplate.N],s=new byte[ResultTemplate.N];Arrays.fill(s,(byte)120);
  ResultTemplate t=new ResultTemplate(b,s);
  check(t.ready()&&t.match(b)==1&&t.match(s)==2,"distinct templates");
  byte[] mid=new byte[ResultTemplate.N];Arrays.fill(mid,(byte)60);
  check(t.match(mid)==0&&!new ResultTemplate(b,b).ready(),"ambiguous rejected");
  PitchResultGate g=new PitchResultGate();
  g.update(0,900);g.pitch(1,1000,920);
  check(g.update(2,950)==0&&g.update(2,980)==0,"premature rejected");
  g.update(0,990);check(g.update(2,1010)==0&&g.update(2,1040)==2,"stable result");
  check(g.update(2,1080)==0,"one label per pitch");
  g.pitch(2,1500,1400);check(g.update(2,1510)==0&&g.update(2,1550)==0,"stale label rejected");
  g.update(0,1560);g.update(0,1700);g.update(0,1850);g.update(0,1900);g.pitch(3,2000,1900);
  check(g.update(1,2010)==0&&g.update(1,2040)==1,"next pitch");
  check(g.matches(3),"result belongs to armed pitch");
  g.disarm();check(!g.matches(3),"disarm invalidates old result");
  check(!g.pitch(0,2100,2000),"invalid pitch rejected");
  check(!g.pitch(4,3000,2000),"distant crossing rejected");
  System.out.println("ResultCollectionTest PASS");
 }
}
