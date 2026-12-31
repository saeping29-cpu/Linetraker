package com.example.linetracker;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

public final class ProbabilityCalibrationTest {
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    static ProbabilityCalibration load(String s) throws Exception {
        return ProbabilityCalibration.load(new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8)));
    }
    static PitchForecastModel.Forecast f(double eta,double p) {
        return new PitchForecastModel.Forecast(1,100,150,250,190,75,8,eta,2,1,0,4,
            PitchForecastModel.Call.UNCERTAIN,false,true,p);
    }
    public static void main(String[] args) throws Exception {
        check(load("version=1\nslope=NaN\nintercept=0\nthreshold=.9")==null,"invalid");
        var c=load("version=1\nslope=1\nintercept=0\nthreshold=.9");
        check(c!=null && c.accepts(f(80,.95)) && !c.accepts(f(80,.7)),"sigmoid");
        check(!c.applies(f(50,.95)) && !c.applies(f(80,Double.NaN)),"scope");
        var policy=new StrikeDecisionPolicy(c);
        check(policy.evaluate(f(80,.95),null,150)==PitchForecastModel.Call.STRIKE,"calibrated acceptance");
        check(policy.evaluate(f(80,.7),null,150)==PitchForecastModel.Call.UNCERTAIN,"calibrated rejection");
        System.out.println("ProbabilityCalibrationTest PASS");
    }
}
