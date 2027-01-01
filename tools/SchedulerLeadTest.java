package com.example.linetracker;
public final class SchedulerLeadTest {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args){
        SchedulerLead s=new SchedulerLead();
        s.observe(100,106);s.observe(200,206);check(s.milliseconds()==0);
        s.observe(300,306);check(s.milliseconds()==6);
        s.observe(400,900);check(s.milliseconds()==6);
        for(int i=0;i<20;i++)s.observe(1000+i*100,1020+i*100);
        check(s.milliseconds()==8);
        s.reset();check(s.milliseconds()==0);
        System.out.println("SchedulerLeadTest PASS");
    }
}
