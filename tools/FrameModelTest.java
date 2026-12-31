package com.example.linetracker;
import java.io.FileInputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.zip.GZIPInputStream;
public final class FrameModelTest {
 private static void check(boolean v,String msg){if(!v)throw new AssertionError(msg);}
 private static BallTrackletSelector.Observation p(long t,int x,int y,double s){return new BallTrackletSelector.Observation(t,x,y,s);}
 public static void main(String[] args)throws Exception {
  FrameBallSelector s=new FrameBallSelector();
  check(s.select(Collections.singletonList(p(1000,60,80,.40)),1000,false,false)==null,"weak point cannot start");
  BallTrackletSelector.Observation first=p(1025,60,80,.60);
  check(s.select(Collections.singletonList(first),1025,false,false)==first,"strong observed point");
  BallTrackletSelector.Observation second=p(1050,62,87,.25);
  check(s.select(Arrays.asList(p(1050,110,80,.50),second),1050,false,false)==second,"nearby weak observed point");
  check(s.select(Collections.emptyList(),1075,false,false)==null,"no generated position");
  s.reset();
  s.select(Collections.singletonList(p(2000,61,143,.8)),2000,false,false);
  s.select(Collections.singletonList(p(2025,64,154,.8)),2025,false,false);
  BallTrackletSelector.Observation fast=p(2050,69,192,.28);
  check(s.select(Collections.singletonList(fast),2050,false,false)==fast,"allow measured perspective acceleration");
  s.reset();
  check(s.select(Collections.singletonList(p(1100,66,101,.9)),1100,false,true)==null,"scene cut suppresses selection");
  check(s.select(Collections.singletonList(p(1125,66,101,.25)),1125,false,false)==null,"cut clears continuity");
  check(s.select(Collections.singletonList(p(1150,67,109,.9)),1150,true,false)==null,"banner suppresses selection");
  BallForest model=new BallForest(new GZIPInputStream(new FileInputStream(args[0])));
  check(model.featureCount==427,"feature schema");
  int n=152*275;float[] gray=new float[n],old=new float[n],older=new float[n],dog=new float[n],motion=new float[n],fv=new float[427];
  byte[] hsv=new byte[n*3];
  for(int i=0;i<n;i++){gray[i]=(i*17+23)%256;old[i]=(i*13+5)%256;older[i]=(i*7+91)%256;dog[i]=(i%11)-2;motion[i]=i%19;}
  BallFrameFeatures desc=new BallFrameFeatures();
  double[] expected={.036005642335331,.03185617244994122,.0440450877170714};
  double[] sums={55.031489863060415,79.59089536825195,88.14887141715735};
  int k=0;
  for(int[] xy:new int[][]{{0,0},{61,83},{151,274}}) {
   desc.fill(fv,gray,hsv,old,older,dog,motion,xy[0],xy[1]);
   double sum=0;for(float v:fv)sum+=v;
   check(Math.abs(sum-sums[k])<1e-4,"descriptor parity");
   check(Math.abs(model.predict(fv)-expected[k])<1e-7,"exported model parity");
   k++;
  }
  System.out.println("FrameModel tests passed");
 }
}
