package com.example.linetracker;
import java.nio.file.*;
import java.util.*;

/** Offline comparison at identical previously logged forecast frames.
 * TSV: t0,y0,t1,y1,t2,x2,y2,prevX,oldEta,target,cross,rawGrayPath.
 * Times/coordinates are in ms and detector grid units. */
public final class ApproachVideoReplay {
    public static void main(String[] args)throws Exception {
        int n=0,shapes=0,alignedCount=0;
        double oldSum=0,newSum=0;
        for(String row:Files.readAllLines(Path.of(args[0]))){
            String[] a=row.split("\t",-1);
            long t0=Long.parseLong(a[0]),t1=Long.parseLong(a[2]),t2=Long.parseLong(a[4]);
            double y0=Double.parseDouble(a[1]),y1=Double.parseDouble(a[3]),x2=Double.parseDouble(a[5]),y2=Double.parseDouble(a[6]),px=Double.parseDouble(a[7]),old=Double.parseDouble(a[8]),target=Double.parseDouble(a[9]),cross=Double.parseDouble(a[10]);
            BallStreak.Shape shape=null;
            if(!a[11].isEmpty()){
                byte[] raw=Files.readAllBytes(Path.of(a[11]));
                float[] gray=new float[raw.length];for(int i=0;i<raw.length;i++)gray[i]=raw[i]&255;
                shape=new BallStreak().measure(gray,152,275,(int)Math.round(x2),(int)Math.round(y2));
            }
            boolean aligned=shape!=null&&shape.agrees(x2-px,y2-y1);
            double local=ApproachTiming.acceleratedEta(t0,y0,t1,y1,t2,y2,target);
            double next=ApproachTiming.blend(old,local,aligned);
            double oldError=Math.abs(t2+old-cross),newError=Math.abs(t2+next-cross);
            n++;if(shape!=null)shapes++;if(aligned)alignedCount++;
            oldSum+=oldError;newSum+=newError;
            System.out.printf(Locale.ROOT,"t=%d local=%.1f shape=%s aligned=%s old_error=%.1f new_error=%.1f%n",t2,local,shape!=null,aligned,oldError,newError);
        }
        System.out.printf(Locale.ROOT,"n=%d shapes=%d aligned=%d MAE old=%.1f new=%.1f ms%n",n,shapes,alignedCount,oldSum/Math.max(1,n),newSum/Math.max(1,n));
    }
}
