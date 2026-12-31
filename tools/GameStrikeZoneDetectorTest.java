package com.example.linetracker;

import java.util.Arrays;

public final class GameStrikeZoneDetectorTest {
    private static final int W=152,H=275;
    private static void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
    private static byte[] image(int left,int top,int right,int bottom,boolean white) {
        byte[] hsv=new byte[W*H*3];
        for(int i=0;i<W*H;i++){hsv[3*i+1]=(byte)120;hsv[3*i+2]=(byte)115;}
        for(int y=top;y<=bottom;y++)for(int x=left;x<=right;x++) {
            if(x!=left && x!=right && y!=top && y!=bottom)continue;
            int i=3*(y*W+x);
            hsv[i+1]=(byte)(white?20:220);hsv[i+2]=(byte)230;
        }
        return hsv;
    }
    public static void main(String[] args) {
        var d=new GameStrikeZoneDetector();
        byte[] first=image(35,101,116,212,true);
        var z=d.find(first);
        check(z!=null && Math.abs(z.left-35)<=1 && Math.abs(z.top-101)<=1 &&
            Math.abs(z.right-116)<=1 && Math.abs(z.bottom-212)<=1,"white outline");
        check(d.find(image(35,101,116,212,false))==null,"ignore app yellow guide");
        d.update(first,0);d.update(first,300);
        check(d.current(300)==null,"requires confirmation");
        d.update(first,600);check(d.current(600)!=null,"locks after three");
        byte[] moved=image(20,85,130,230,true);
        d.update(moved,900);check(d.current(900)==null,"suspend on changed outline");
        d.update(moved,1200);d.update(moved,1500);
        check(d.current(1500)!=null && Math.abs(d.current(1500).left-20)<=1,"reacquire");
        check(d.current(9501)==null,"expire old zone");
        d.reset();check(d.current(0)==null,"reset");
        byte[] blank=new byte[W*H*3];Arrays.fill(blank,(byte)0);
        check(d.find(blank)==null,"reject empty screen");
        System.out.println("GameStrikeZoneDetectorTest PASS");
    }
}
