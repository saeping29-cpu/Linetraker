package com.example.linetracker;

/** Associates a new, stable result appearance with exactly one recent pitch. */
public final class PitchResultGate {
    private long pitch=-1,cross=-1,armed=-1,first=-1,last=-1;
    private int current,frames;
    private boolean clearSeen,consumed;
    public void pitch(long id,long crossing,long now){
        if(id<=0||crossing<now-100||crossing>now+500)return;
        if(id!=pitch){pitch=id;armed=now;consumed=false;clearSeen=current==0;}
        cross=crossing;
    }
    public void reset(){pitch=cross=armed=first=last=-1;current=frames=0;clearSeen=consumed=false;}
    /** Returns a label only on a new stable appearance after the crossing. */
    public int update(int label,long now){
        if(last>=0&&(now<last||now-last>150)){current=frames=0;first=-1;clearSeen=false;}
        last=now;
        if(label==0){current=frames=0;first=-1;clearSeen=true;return 0;}
        if(label!=current){current=label;first=now;frames=1;}else frames++;
        if(consumed||pitch<0||!clearSeen||frames<2||now-first<25||
           first<cross-30||first>cross+1500||now>armed+2100)return 0;
        consumed=true;return label;
    }
}
