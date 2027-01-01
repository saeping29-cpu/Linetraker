package com.example.linetracker;

/** Convert producer timestamps only after they match the monotonic clock. */
public final class FrameCaptureClock {
    private long last=-1;
    private int valid;
    private boolean everVerified;
    public void reset(){last=-1;valid=0;everVerified=false;}
    public boolean verified(){return valid>=3;}
    public long captureMs(long imageNs,long monotonicNs,long elapsedMs){
        if(imageNs<=0 || monotonicNs<imageNs || monotonicNs-imageNs>500_000_000L){
            last=-1;valid=0;
            return everVerified ? -1 : elapsedMs;
        }
        if(last>=0 && imageNs<last){last=-1;valid=0;}
        if(imageNs!=last){valid=Math.min(3,valid+1);last=imageNs;}
        if(!verified())return everVerified ? -1 : elapsedMs;
        everVerified=true;
        return Math.max(0,elapsedMs-(monotonicNs-imageNs)/1_000_000L);
    }
}
