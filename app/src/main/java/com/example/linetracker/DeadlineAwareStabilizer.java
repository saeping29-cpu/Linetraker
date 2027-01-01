package com.example.linetracker;

/** Causal reservation update: a newly measured third point must be allowed
 * to correct a tentative two-point deadline. Keep age of the actual observation,
 * never synthesize a measurement, and reject extreme unexplained jumps. */
public final class DeadlineAwareStabilizer {
    private PitchForecastModel.Forecast last;
    private long release=-1;
    public void reset(){last=null;release=-1;}
    public CrossingStabilizer.Update update(PitchForecastModel.Forecast raw,long id,long now,long delay){
        if(raw==null||raw.call!=PitchForecastModel.Call.STRIKE||raw.crossed||now<raw.observedAtMs
            ||now-raw.observedAtMs>PitchForecastModel.MAX_FRAME_AGE_MS||raw.crossingMs<=raw.observedAtMs){
            reset();return new CrossingStabilizer.Update(null,"invalid");
        }
        if(last==null||last.pitchId!=raw.pitchId||id!=release){
            last=raw;release=id;return new CrossingStabilizer.Update(raw,"initial");
        }
        if(raw.observedAtMs<=last.observedAtMs)return new CrossingStabilizer.Update(last,"duplicate");
        long delta=raw.crossingMs-last.crossingMs;
        if(Math.abs(delta)>65&&raw.samples<=last.samples&&raw.samples<4){
            reset();return new CrossingStabilizer.Update(null,"inconsistent_jump");
        }
        // Additional measured points are stronger evidence than the initial prior.
        if(raw.samples>last.samples || Math.abs(delta)>12 || now>=last.crossingMs-delay-12){
            last=raw;return new CrossingStabilizer.Update(raw,"new_measurement");
        }
        long crossing=last.crossingMs+Math.round(.8*delta);
        if(crossing<=raw.observedAtMs){reset();return new CrossingStabilizer.Update(null,"crossing_passed");}
        last=raw.withCrossing(crossing);return new CrossingStabilizer.Update(last,"light_smoothing");
    }
}
