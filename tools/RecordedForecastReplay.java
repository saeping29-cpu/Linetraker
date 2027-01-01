package com.example.linetracker;
import java.nio.file.*;

/** Replay normalized ROI detections from a TSV. Fixed score and zone permit version comparison. */
public final class RecordedForecastReplay {
    public static void main(String[] args)throws Exception{
        PitchForecastModel model=new PitchForecastModel();
        double target=(.60-.24)/.51*275;
        for(String row:Files.readAllLines(Path.of(args[0]))){
            String[] a=row.split("\\t",-1);
            long t=Long.parseLong(a[0]);
            if(a[3].equals("1")){model.reset();continue;}
            if(a[1].isEmpty()){model.missing(t);continue;}
            double x=Double.parseDouble(a[1]),y=Double.parseDouble(a[2]);
            var f=model.observe(t,x,y,.75,28.5,123.5,target);
            if(f!=null && !f.crossed)
                System.out.printf(java.util.Locale.ROOT,"%d\t%d\t%.3f\t%s%n",t,f.crossingMs,f.crossingX,f.call);
        }
    }
}
