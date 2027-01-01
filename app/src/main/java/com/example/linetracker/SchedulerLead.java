package com.example.linetracker;

/** Estimates main-looper wakeup delay only. Game input latency remains separate. */
public final class SchedulerLead {
    private double estimate;
    private int samples;
    public void reset(){estimate=0;samples=0;}
    public void observe(long scheduled,long actual){
        if(scheduled<0 || actual<scheduled || actual-scheduled>30)return;
        double late=actual-scheduled;
        estimate=samples==0?late:estimate*.8+late*.2;
        samples=Math.min(100,samples+1);
    }
    public long milliseconds(){return samples<3?0:Math.min(8,Math.max(0,Math.round(estimate)));}
}
