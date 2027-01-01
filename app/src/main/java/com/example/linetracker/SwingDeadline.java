package com.example.linetracker;

/** Pure deadline policy, shared by scheduler and regression tests. */
public final class SwingDeadline {
    public static final long MAX_LATE_MS=24;
    public enum Action { WAIT, FIRE, EXPIRED, NO_STRIKE }
    public static final class Plan {
        public final long crossingMs,inputDelayMs,dispatchMs,frameAgeMs;
        private Plan(long crossing,long delay,long observed,long now){
            crossingMs=crossing;inputDelayMs=Math.max(0,Math.min(150,delay));
            dispatchMs=crossingMs-inputDelayMs;frameAgeMs=now-observed;
        }
    }
    public static Plan plan(PitchForecastModel.Forecast f,long inputDelay,long now){
        return new Plan(f.crossingMs,inputDelay,f.observedAtMs,now);
    }
    public static long due(PitchForecastModel.Forecast f,long latency){
        return plan(f,latency,f.observedAtMs).dispatchMs;
    }
    /** A single missing observation may keep an existing reservation only
     * while its last measured forecast is still eligible. Scene cuts never bridge. */
    public static boolean canBridgeMissing(PitchForecastModel.Forecast f,long now,long latency,boolean blocked){
        if(blocked)return false;
        Action a=decide(f,now,latency);
        return a==Action.WAIT || a==Action.FIRE;
    }
    /** A same-release measurement can preserve a reservation when the new
     * fit is temporarily missing, but cannot extend its age or change its ETA. */
    public static boolean canBridgeMeasured(PitchForecastModel.Forecast f,long now,long latency,
            long sample,double x,double y,double previousX,double previousY){
        if(!canBridgeMissing(f,now,latency,false)||sample<=f.observedAtMs||
            sample>=f.crossingMs||sample>now||y>=f.targetY||y<previousY||
            !Double.isFinite(x)||!Double.isFinite(y)||!Double.isFinite(previousX)||!Double.isFinite(previousY))return false;
        double a=(sample-f.observedAtMs)/(double)(f.crossingMs-f.observedAtMs);
        double ex=previousX+(f.crossingX-previousX)*a,ey=previousY+(f.targetY-previousY)*a;
        return Math.abs(x-ex)<=Math.max(4,Math.min(9,f.xUncertainty*.65)) &&
            Math.abs(y-ey)<=Math.max(4,Math.min(9,2*f.residual+2));
    }
    public static Action decide(PitchForecastModel.Forecast f,long now,long latency){
        if(f==null||f.call!=PitchForecastModel.Call.STRIKE)return Action.NO_STRIKE;
        if(f.crossed||now<f.observedAtMs||now-f.observedAtMs>PitchForecastModel.MAX_FRAME_AGE_MS
            ||now>=f.crossingMs||now-due(f,latency)>MAX_LATE_MS)return Action.EXPIRED;
        return now>=due(f,latency)?Action.FIRE:Action.WAIT;
    }
}

