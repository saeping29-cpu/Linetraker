package com.example.linetracker;

public final class GameGuessHitDetectorTest {
    private static final int W=152,H=275;
    private static final GameStrikeZoneDetector.Zone Z=
        new GameStrikeZoneDetector.Zone(45,85,108,225,70);
    private static void check(boolean ok,String message) {
        if(!ok)throw new AssertionError(message);
    }
    private static byte[] field() {
        byte[] hsv=new byte[W*H*3];
        for(int i=0;i<W*H;i++){
            hsv[3*i]=60;hsv[3*i+1]=(byte)150;hsv[3*i+2]=(byte)145;
        }
        return hsv;
    }
    private static void pixel(byte[] a,int x,int y,int h,int s,int v) {
        int i=3*(y*W+x);a[i]=(byte)h;a[i+1]=(byte)s;a[i+2]=(byte)v;
    }
    private static byte[] mark(int hue) {
        byte[] a=field();
        for(int y=167;y<185;y++)for(int x=78;x<96;x++)pixel(a,x,y,hue,235,240);
        return a;
    }
    private static GameGuessHitDetector ready() {
        GameGuessHitDetector d=new GameGuessHitDetector();
        for(long t:new long[]{0,16,32,48})d.update(field(),Z,t);
        return d;
    }
    public static void main(String[] args) {
        GameGuessHitDetector d=ready();
        d.update(field(),Z,64);
        check(d.reading(64)==null,"static green field is not a ball cue");
        byte[] outline=field();
        for(int x=76;x<=96;x++){pixel(outline,x,165,28,235,240);pixel(outline,x,185,28,235,240);}
        for(int y=165;y<=185;y++){pixel(outline,76,y,28,235,240);pixel(outline,96,y,28,235,240);}
        d.update(outline,Z,80);
        check(d.reading(80)==null,"thin HUD outline rejected");
        d=ready();
        d.update(mark(28),Z,64);
        GameGuessHitDetector.Reading yellow=d.reading(64);
        check(yellow!=null && yellow.call==PitchForecastModel.Call.STRIKE,"yellow strike");
        d.update(mark(28),Z,80);
        check(d.reading(80).firstMs==64,"same mark keeps its onset");
        d.update(mark(28),Z,600);
        check(d.reading(600)==null,"old mark cannot be reused");
        d.update(field(),Z,720);
        d.update(field(),Z,840);
        d.update(mark(60),Z,856);
        GameGuessHitDetector.Reading green=d.reading(856);
        check(green!=null && green.call==PitchForecastModel.Call.BALL,"green ball");
        check(green.valid(900) && !green.valid(1000),"freshness");
        d.update(null,Z,900);
        check(d.reading(900)==null,"invalid frame resets");
        d=ready();
        byte[] outside=field();
        for(int y=20;y<40;y++)for(int x=10;x<30;x++)pixel(outside,x,y,28,235,240);
        d.update(outside,Z,64);
        check(d.reading(64)==null,"outside game zone rejected");
        PitchForecastModel.Forecast f=new PitchForecastModel.Forecast(1,50,70,150,200,
            80,5,80,2,1,0,3,PitchForecastModel.Call.BALL,false);
        check(yellow.matches(f) && f.withCall(yellow.call).call==PitchForecastModel.Call.STRIKE
            && f.withCall(yellow.call).crossingMs==150,"override call only");
        PitchForecastModel.Forecast next=new PitchForecastModel.Forecast(2,1000,1020,1100,200,
            80,5,80,2,1,0,3,PitchForecastModel.Call.STRIKE,false);
        check(!yellow.matches(next),"previous pitch cue rejected");
        System.out.println("GameGuessHitDetectorTest PASS");
    }
}
