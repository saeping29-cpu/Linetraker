package com.example.linetracker;

/** Stabilizes the deadline for one measured strike. Never creates a strike call. */
public final class CrossingStabilizer {
    public static final class Update {
        public final PitchForecastModel.Forecast forecast;
        public final String reason;
        Update(PitchForecastModel.Forecast forecast, String reason) {
            this.forecast=forecast; this.reason=reason;
        }
    }
    private PitchForecastModel.Forecast last;
    private long release=-1, pendingCross=-1, pendingObserved=-1;
    private int pendingCount;
    public void reset() { last=null; release=-1; clearPending(); }
    private void clearPending() { pendingCross=-1; pendingObserved=-1; pendingCount=0; }

    public Update update(PitchForecastModel.Forecast raw, long releaseId, long now, long delay) {
        if (raw==null || raw.call!=PitchForecastModel.Call.STRIKE || raw.crossed ||
            now<raw.observedAtMs || now-raw.observedAtMs>PitchForecastModel.MAX_FRAME_AGE_MS ||
            raw.crossingMs<=raw.observedAtMs) {
            reset(); return new Update(null,"invalid");
        }
        if (last==null || last.pitchId!=raw.pitchId || release!=releaseId) {
            reset(); last=raw; release=releaseId;
            return new Update(last,"initial");
        }
        if (raw.observedAtMs<=last.observedAtMs) return new Update(last,"duplicate");
        long delta=raw.crossingMs-last.crossingMs;
        long remaining=last.crossingMs-now;
        // A late, divergent fit must not refresh the age of the last good measurement.
        long gate=remaining<=100?12:remaining<=200?20:28;
        if (Math.abs(delta)>gate) {
            if (pendingCount>0 && raw.observedAtMs>pendingObserved &&
                Math.abs(raw.crossingMs-pendingCross)<=12) {
                pendingCount++;
            } else {
                pendingCount=1;
            }
            pendingCross=raw.crossingMs; pendingObserved=raw.observedAtMs;
            if (pendingCount<2 || now>=last.crossingMs-delay-15) {
                return new Update(last,"outlier_held");
            }
            // Two consistent new measurements can move the deadline, in bounded steps.
            long cross=last.crossingMs+Math.max(-12,Math.min(12,delta));
            if(cross<=raw.observedAtMs) { reset(); return new Update(null,"crossing_passed"); }
            last=raw.withCrossing(cross);
            clearPending();
            return new Update(last,"confirmed_shift");
        }
        clearPending();
        long step=Math.round(delta*.45);
        step=Math.max(-6,Math.min(6,step));
        // Close to input time, do not postpone a reservation on a small fluctuation.
        if(now>=last.crossingMs-delay-15 && step>0) step=0;
        long cross=last.crossingMs+step;
        if(cross<=raw.observedAtMs) { reset(); return new Update(null,"crossing_passed"); }
        last=raw.withCrossing(cross);
        return new Update(last,"smoothed");
    }
}
