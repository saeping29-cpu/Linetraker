package com.example.linetracker;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/** Optional sigmoid calibration, fitted on independently labeled pitches. */
public final class ProbabilityCalibration {
    private final double slope, intercept, threshold;
    private ProbabilityCalibration(double slope,double intercept,double threshold) {
        this.slope=slope;this.intercept=intercept;this.threshold=threshold;
    }
    public static ProbabilityCalibration load(InputStream in) throws IOException {
        Properties p=new Properties();p.load(in);
        try {
            if(!"1".equals(p.getProperty("version")))return null;
            double a=Double.parseDouble(p.getProperty("slope"));
            double b=Double.parseDouble(p.getProperty("intercept"));
            double t=Double.parseDouble(p.getProperty("threshold"));
            if(!Double.isFinite(a)||!Double.isFinite(b)||!Double.isFinite(t)||
                a<=0||a>100||Math.abs(b)>100||t<.5||t>=1)return null;
            return new ProbabilityCalibration(a,b,t);
        } catch (RuntimeException e) { return null; }
    }
    public boolean applies(PitchForecastModel.Forecast f) {
        return f!=null && f.etaMs>=65 && f.etaMs<=95 &&
            Double.isFinite(f.rawStrikeProbability) &&
            f.rawStrikeProbability>=0 && f.rawStrikeProbability<=1;
    }
    public double probability(double raw) {
        double p=Math.max(1e-6,Math.min(1-1e-6,raw));
        double z=slope*Math.log(p/(1-p))+intercept;
        if(z>=0)return 1/(1+Math.exp(-z));
        double e=Math.exp(z);return e/(1+e);
    }
    public boolean accepts(PitchForecastModel.Forecast f) {
        return applies(f) && probability(f.rawStrikeProbability)>=threshold;
    }
}
