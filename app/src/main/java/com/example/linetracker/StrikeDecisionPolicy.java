package com.example.linetracker;

/** Combines a measured trajectory with the optional, pitch-associated game cue. */
public final class StrikeDecisionPolicy {
    private final ProbabilityCalibration calibration;
    public StrikeDecisionPolicy() { this(null); }
    public StrikeDecisionPolicy(ProbabilityCalibration calibration) { this.calibration=calibration; }
    private long pitch = -1, cueFirst = -1;
    private PitchForecastModel.Call latchedCue;
    private boolean confirmed;

    public void reset() { pitch = cueFirst = -1; latchedCue = null; confirmed = false; }

    public PitchForecastModel.Call evaluate(PitchForecastModel.Forecast f,
            GameGuessHitDetector.Reading cue, long now) {
        if (f == null || f.crossed || now < f.observedAtMs ||
                now - f.observedAtMs > PitchForecastModel.MAX_FRAME_AGE_MS)
            return PitchForecastModel.Call.UNCERTAIN;
        if (pitch != f.pitchId) {
            pitch = f.pitchId; cueFirst = -1; latchedCue = null; confirmed = false;
        }
        if (cue != null && cue.valid(now) && cue.matches(f)) {
            if (cueFirst != cue.firstMs) {
                // Once a ball cue is associated, never reverse it within this pitch.
                if (latchedCue != PitchForecastModel.Call.BALL || !confirmed) {
                    cueFirst = cue.firstMs; latchedCue = cue.call; confirmed = false;
                }
            }
            if (cueFirst == cue.firstMs && latchedCue == cue.call) {
                if (cue.lastMs - cue.firstMs >= 16) confirmed = true;
                // A single green frame blocks the current dispatch, but only
                // a sustained cue is retained after it disappears.
            }
        }
        // A single green frame pauses input. Only a sustained cue is
        // retained as the ball call after the mark disappears.
        if (latchedCue == PitchForecastModel.Call.BALL && confirmed)
            return PitchForecastModel.Call.BALL;
        if (cue!=null && cue.valid(now) && cue.matches(f) &&
            cue.call==PitchForecastModel.Call.BALL)
            return PitchForecastModel.Call.UNCERTAIN;
        if (f.call == PitchForecastModel.Call.BALL) return PitchForecastModel.Call.BALL;
        if (calibration != null && calibration.applies(f)) {
            if (!calibration.accepts(f)) return PitchForecastModel.Call.UNCERTAIN;
            if (f.centerInZone) return PitchForecastModel.Call.STRIKE;
        }
        if (f.call == PitchForecastModel.Call.STRIKE) return PitchForecastModel.Call.STRIKE;
        // A yellow cue can resolve a boundary prediction only when the predicted
        // center is inside the measured zone and the uncertainty is bounded.
        if (latchedCue == PitchForecastModel.Call.STRIKE && confirmed &&
                cue != null && cue.valid(now) && cue.matches(f) && cue.firstMs == cueFirst &&
                f.centerInZone && f.xUncertainty <= 15)
            return PitchForecastModel.Call.STRIKE;
        return PitchForecastModel.Call.UNCERTAIN;
    }
}
