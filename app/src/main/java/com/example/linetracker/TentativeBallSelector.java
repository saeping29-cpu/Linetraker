package com.example.linetracker;

import java.util.List;

/** Recovery for display only. Never supplies a confirmed release or a swing forecast. */
final class TentativeBallSelector {
    private final BallTrackletSelector temporal=new BallTrackletSelector();
    void reset(){temporal.reset();}
    BallTrackletSelector.Observation select(List<BallTrackletSelector.Observation> candidates){
        var track=temporal.select(candidates,false,false);
        if(track!=null)return track;
        BallTrackletSelector.Observation best=null;
        for(var c:candidates)
            if(c.score>=.45 && (best==null || c.score>best.score))best=c;
        return best;
    }
}
