package com.example.linetracker;

/** Convert a producer timestamp only after it repeatedly matches the monotonic clock.
 * Android producers may use different time bases. Fall back to acquisition time if unverified. */
public final class FrameCaptureClock {
    private long last=-1;
    private int valid;
    public void reset(){last=-1;valid=0;}
    public boolean verified(){return valid>=3;}
    public long captureMs(long imageNs,long monotonicNs,long elapsedMs){
        if(imageNs<=0 || monotonicNs<imageNs || monotonicNs-imageNs>500_000_000L){
            reset();return elapsedMs;
        }
        if(last>=0 && imageNs<last){reset();}
        if(imageNs!=last){valid=Math.min(3,valid+1);last=imageNs;}
        if(!verified())return elapsedMs;
        return Math.max(0,elapsedMs-(monotonicNs-imageNs)/1_000_000L);
    }
}
