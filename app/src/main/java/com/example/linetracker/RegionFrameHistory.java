package com.example.linetracker;

import android.os.Handler;
import android.os.SystemClock;
import org.opencv.core.Mat;

/**
 * Time-limited history of cropped detector images. Access only on the vision
 * handler. Expiration is also scheduled when no more frames arrive.
 */
final class RegionFrameHistory {
    private static final long RETENTION_MS = 1000;
    // Bound native memory even if a device delivers unusually many frames.
    private static final int CAPACITY = 120;
    private final Handler handler;
    private final Mat[] images = new Mat[CAPACITY];
    private final long[] times = new long[CAPACITY];
    private int head, size;
    private boolean scheduled;
    private final Runnable cleanup = new Runnable() {
        @Override public void run() {
            scheduled=false;
            prune(SystemClock.elapsedRealtime());
            schedule();
        }
    };

    RegionFrameHistory(Handler handler) { this.handler=handler; }

    void prune(long now) {
        while(size>0 && now-times[head]>=RETENTION_MS) {
            images[head].release();
            times[head]=0;
            head=(head+1)%CAPACITY;
            size--;
        }
    }

    private void schedule() {
        if(scheduled || size==0) return;
        long delay=Math.max(1, times[head]+RETENTION_MS-SystemClock.elapsedRealtime());
        scheduled=handler.postDelayed(cleanup,delay);
    }

    /** Copies only the already cropped and resized ROI into native memory. */
    void append(Mat roi, long now) {
        prune(now);
        if(size==CAPACITY) {
            // Reuse the oldest slot when the frame-rate limit is reached.
            times[head]=0;
            head=(head+1)%CAPACITY;
            size--;
        }
        int slot=(head+size)%CAPACITY;
        if(images[slot]==null) images[slot]=new Mat();
        roi.copyTo(images[slot]);
        times[slot]=now;
        size++;
        schedule();
    }

    Mat recent(int offset) {
        if(offset<0 || offset>=size) return null;
        return images[(head+size-1-offset+CAPACITY)%CAPACITY];
    }
    long timestamp(int offset) {
        if(offset<0 || offset>=size) return 0;
        return times[(head+size-1-offset+CAPACITY)%CAPACITY];
    }
    void clear() {
        handler.removeCallbacks(cleanup);
        scheduled=false;
        for(int i=0;i<CAPACITY;i++) {
            if(images[i]!=null) images[i].release();
            times[i]=0;
        }
        head=0; size=0;
    }
}
