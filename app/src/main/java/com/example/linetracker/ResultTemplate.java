package com.example.linetracker;

/** Small RGB result-region templates. A match must be separated from the other label. */
public final class ResultTemplate {
    public static final int W=24,H=12,N=W*H*3;
    private final byte[] ball,strike;
    public ResultTemplate(byte[] ball,byte[] strike){
        this.ball=ball==null?null:ball.clone();this.strike=strike==null?null:strike.clone();
    }
    public boolean ready(){
        return ball!=null&&strike!=null&&ball.length==N&&strike.length==N&&distance(ball,strike)>=18;
    }
    private static double distance(byte[] a,byte[] b){
        double d=0;for(int i=0;i<N;i++)d+=Math.abs((a[i]&255)-(b[i]&255));return d/N;
    }
    /** 0 unknown, 1 ball, 2 strike. */
    public int match(byte[] frame){
        if(!ready()||frame==null||frame.length!=N)return 0;
        double b=distance(frame,ball),s=distance(frame,strike);
        if(Math.min(b,s)>22||Math.abs(b-s)<12)return 0;
        return b<s?1:2;
    }
}
