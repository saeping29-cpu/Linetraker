package com.example.linetracker;

public final class StrikeDecisionPolicyTest {
    static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
    static PitchForecastModel.Forecast f(long id,PitchForecastModel.Call call,boolean center,double sigma) {
        return new PitchForecastModel.Forecast(id,1000,1050,1150,190,75,sigma,100,2,1,0,4,call,false,center);
    }
    static GameGuessHitDetector.Reading cue(int hue,long first,long last) {
        int w=152,h=275;
        byte[] bg=new byte[w*h*3], mark=new byte[w*h*3];
        for(int i=0;i<w*h;i++){
            bg[3*i]=60;bg[3*i+1]=(byte)150;bg[3*i+2]=(byte)145;
        }
        System.arraycopy(bg,0,mark,0,bg.length);
        for(int y=167;y<185;y++)for(int x=78;x<96;x++){
            int i=3*(y*w+x);mark[i]=(byte)hue;mark[i+1]=(byte)235;mark[i+2]=(byte)240;
        }
        var z=new GameStrikeZoneDetector.Zone(45,85,108,225,70);
        var d=new GameGuessHitDetector();
        for(long t=first-64;t<first;t+=16)d.update(bg,z,t);
        d.update(mark,z,first);
        if(last>first)d.update(mark,z,last);
        return d.reading(last);
    }
    public static void main(String[] args) {
        var p=new StrikeDecisionPolicy();
        var strike=PitchForecastModel.Call.STRIKE;
        var ball=PitchForecastModel.Call.BALL;
        var uncertain=PitchForecastModel.Call.UNCERTAIN;
        check(p.evaluate(f(1,strike,true,5),null,1050)==strike,"clear trajectory strike");
        var green=cue(60,1010,1026);
        check(green!=null,"green cue generated");
        check(p.evaluate(f(1,strike,true,5),green,1050)==ball,"green veto");
        check(p.evaluate(f(1,strike,true,5),null,1060)==ball,"green remains for pitch");
        check(p.evaluate(f(2,uncertain,true,8),null,1050)==uncertain,"new pitch clears veto");
        var yellow1=cue(28,1010,1010);
        var yellow2=cue(28,1010,1026);
        check(p.evaluate(f(2,uncertain,true,8),yellow1,1050)==uncertain,"single yellow cannot resolve");
        check(p.evaluate(f(2,uncertain,true,8),yellow2,1050)==strike,"stable yellow resolves boundary");
        check(p.evaluate(f(2,uncertain,true,8),null,1055)==uncertain,"expired yellow not reused");
        check(p.evaluate(f(2,uncertain,false,8),yellow2,1055)==uncertain,"outside center remains uncertain");
        check(p.evaluate(f(2,uncertain,true,25),yellow2,1055)==uncertain,"large uncertainty blocked");
        check(p.evaluate(f(2,ball,true,8),yellow2,1055)==ball,"strong ball not overridden");
        p.reset();
        var greenOne=cue(60,1010,1010);
        check(p.evaluate(f(4,strike,true,5),greenOne,1050)==uncertain,"one green pauses while visible");
        check(p.evaluate(f(4,strike,true,5),null,1055)==strike,"unconfirmed green not latched");
        p.reset();
        var next=new PitchForecastModel.Forecast(3,1400,1450,1550,190,75,5,100,2,1,0,4,strike,false,true);
        check(p.evaluate(next,green,1450)==strike,"old cue cannot affect new pitch");
        check(p.evaluate(next,null,1541)==uncertain,"stale frame blocked");
        check(p.evaluate(null,null,1050)==uncertain,"missing forecast blocked");
        System.out.println("StrikeDecisionPolicyTest PASS");

    }
}
