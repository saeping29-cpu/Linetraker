package com.example.linetracker;

/** Pure deadline policy, shared by scheduler and regression tests. */
public final class SwingDeadline {
    public static final long MAX_LATE_MS=24;
    public enum Action { WAIT, FIRE, EXPIRED, NO_STRIKE }
    public static long due(PitchForecastModel.Forecast f,long latency){
        return f.crossingMs-Math.max(0,Math.min(150,latency));
    }
    /** A single missing observation may keep an existing reservation only
     * while its last measured forecast is still eligible. Scene cuts never bridge. */
    public static boolean canBridgeMissing(PitchForecastModel.Forecast f,long now,long latency,boolean blocked){
        if(blocked)return false;
        Action a=decide(f,now,latency);
        return a==Action.WAIT || a==Action.FIRE;
    }
    public static Action decide(PitchForecastModel.Forecast f,long now,long latency){
        if(f==null||f.call!=PitchForecastModel.Call.STRIKE)return Action.NO_STRIKE;
        if(f.crossed||now<f.observedAtMs||now-f.observedAtMs>PitchForecastModel.MAX_FRAME_AGE_MS
            ||now>=f.crossingMs||now-due(f,latency)>MAX_LATE_MS)return Action.EXPIRED;
        return now>=due(f,latency)?Action.FIRE:Action.WAIT;
    }
}

