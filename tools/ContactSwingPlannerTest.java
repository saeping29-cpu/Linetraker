package com.example.linetracker;

public final class ContactSwingPlannerTest {
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    public static void main(String[] args){
        ContactSwingPlanner p=new ContactSwingPlanner();
        p.observe(1000,75,100,.5);
        check(p.plan(1000,190,70)==null,"not enough evidence");
        p.observe(1016,76,110,.5);
        var a=p.plan(1020,190,70);
        check(a!=null && !a.immediateFallback && a.crossingMs==1144 &&
            a.dispatchMs==1074 && a.inputDelayMs==70,"timed contact");
        check(p.plan(1107,190,70)==null,"stale observation cannot dispatch");
        p.markAttempt(a.pitchId);
        p.observe(1032,77,120,.9);
        check(p.plan(1032,190,70)==null,"only one attempt per pitch");
        p.observe(1500,75,170,.8);
        var b=p.plan(1500,180,70);
        check(b!=null && b.immediateFallback && b.dispatchMs==1500 && b.crossingMs==-1,
            "fresh near-target fallback");
        check(b.pitchId!=a.pitchId,"new pitch after gap");
        p.markAttempt(b.pitchId);
        p.observe(1516,75,175,.9);
        check(p.plan(1516,180,70)==null,"fallback also latched");
        p.reset();
        for(int i=0;i<4;i++)p.observe(2000+16*i,70,100,.95);
        check(p.plan(2048,190,70)==null,"static object does not schedule");
        p.reset();
        p.observe(3000,70,170,.95);
        check(p.plan(3091,180,70)==null,"stale fallback blocked");
        p.reset();
        p.observe(4000,70,100,.7);p.observe(4016,70,110,.7);
        check(p.plan(4016,190,100).dispatchMs==4044,"larger delay dispatches earlier");
        System.out.println("ContactSwingPlannerTest PASS");
    }
}
