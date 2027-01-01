package com.example.linetracker;

public final class CrossingStabilizerTest {
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static PitchForecastModel.Forecast f(long pitch,long obs,long cross,PitchForecastModel.Call call){
        return new PitchForecastModel.Forecast(pitch,obs-40,obs,cross,190,70,5,
            cross-obs,2,.4,0,5,call,false);
    }
    public static void main(String[] args){
        var s=new CrossingStabilizer();
        var strike=PitchForecastModel.Call.STRIKE;
        // Reproduce the recorded forecast jump on release 100.
        var a=s.update(f(11,5485063,5485192,strike),100,5485095,70);
        check(a.forecast.crossingMs==5485192,"initial");
        var b=s.update(f(11,5485079,5485261,strike),100,5485111,70);
        check(b.reason.equals("outlier_held") && b.forecast.crossingMs==5485192,"hold isolated +69ms");
        check(b.forecast.observedAtMs==5485063,"do not refresh held observation");
        check(SwingDeadline.due(b.forecast,70)==5485122,"keep original due");
        check(SwingDeadline.decide(b.forecast,5485122,70)==SwingDeadline.Action.FIRE,"fire original deadline");
        check(SwingDeadline.decide(b.forecast,5485175,70)==SwingDeadline.Action.EXPIRED,"late input blocked");
        var c=s.update(f(11,5485096,5485156,strike),100,5485175,70);
        check(c.reason.equals("outlier_held"),"inconsistent second jump not accepted");
        check(SwingDeadline.decide(c.forecast,5485175,70)==SwingDeadline.Action.EXPIRED,"never resurrect late");
        s.reset();
        s.update(f(1,1000,1200,strike),1,1010,70);
        var d=s.update(f(1,1020,1250,strike),1,1030,70);
        var e=s.update(f(1,1040,1254,strike),1,1050,70);
        check(d.reason.equals("outlier_held") && e.reason.equals("confirmed_shift") &&
            e.forecast.crossingMs==1212,"confirmed change bounded");
        var g=s.update(f(2,2000,2100,strike),2,2010,70);
        check(g.reason.equals("initial") && g.forecast.crossingMs==2100,"new pitch reset");
        check(s.update(f(2,2020,2100,PitchForecastModel.Call.BALL),2,2030,70).forecast==null,"ball never fires");
        check(s.update(f(3,3000,3100,strike),3,3091,70).forecast==null,"stale measurement rejected");
        s.reset();
        s.update(f(4,4000,4120,strike),4,4010,70);
        var h=s.update(f(4,4020,4128,strike),4,4050,70);
        check(h.forecast.crossingMs==4120,"do not postpone near deadline");
        System.out.println("CrossingStabilizerTest PASS");
    }
}
