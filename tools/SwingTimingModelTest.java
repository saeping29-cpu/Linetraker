package com.example.linetracker;

public final class SwingTimingModelTest {
    private static void check(boolean ok, String label) {
        if(!ok) throw new AssertionError(label);
    }
    private static SwingTimingModel.Decision feed(SwingTimingModel m,long t,double x,double y,long lag) {
        return m.observe(t,x,y,.75,28.5,123.5,194,lag);
    }
    public static void main(String[] args) {
        SwingTimingModel m=new SwingTimingModel();
        check(feed(m,1000,70,140,20)==null,"first observation");
        check(feed(m,1025,72,155,20)==null,"second observation");
        SwingTimingModel.Decision d=feed(m,1050,74,170,20);
        check(d!=null && d.crossingMs==1090 && d.dueMs==1070,"linear crossing and latency");
        check(m.fresh(1070) && !m.fresh(1106),"freshness");
        m.markFired();
        check(feed(m,1075,76,185,20)==null && !m.fresh(1075),"one tap per pitch");
        m.missing(1700);
        check(feed(m,1725,70,140,20)==null,"new pitch starts fresh");
        m.reset();
        feed(m,2000,130,140,20); feed(m,2025,132,155,20);
        check(feed(m,2050,134,170,20)==null,"outside strike zone");
        m.reset();
        feed(m,3000,70,140,20); feed(m,3025,70,140,20);
        check(feed(m,3050,70,140,20)==null,"stationary object");
        m.reset();
        feed(m,4000,70,140,20); feed(m,4025,72,155,20);
        check(feed(m,4200,74,170,20)==null,"stale gap");
        check(SwingTimingModel.adjustedLatency(70,-1)==65,"early feedback");
        check(SwingTimingModel.adjustedLatency(70,1)==75,"late feedback");
        check(SwingTimingModel.adjustedLatency(0,-1)==0,"latency lower bound");
        check(SwingTimingModel.adjustedLatency(150,1)==150,"latency upper bound");
        System.out.println("Swing timing tests passed");
    }
}
