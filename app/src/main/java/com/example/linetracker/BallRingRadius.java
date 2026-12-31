package com.example.linetracker;

import java.util.Arrays;

/** Estimates the display radius of the bright component around a measured point.
 * Uses only the current frame. No effect on candidate selection or timing.
 */
final class BallRingRadius {
    private static final int R=24, SIDE=2*R+1;
    private final boolean[] visited=new boolean[SIDE*SIDE];
    private final int[] queue=new int[SIDE*SIDE];
    private final float[] background=new float[16];
    float estimate(float[] gray,int width,int height,int cx,int cy) {
        if(cx<0 || cx>=width || cy<0 || cy>=height || gray.length<width*height) return 4f;
        int sx=cx,sy=cy;
        float peak=gray[cy*width+cx];
        for(int y=Math.max(0,cy-3);y<=Math.min(height-1,cy+3);y++)
            for(int x=Math.max(0,cx-3);x<=Math.min(width-1,cx+3);x++)
                if(gray[y*width+x]>peak) {peak=gray[y*width+x];sx=x;sy=y;}
        if(peak<125 || !Float.isFinite(peak)) return 4f;
        for(int k=0;k<background.length;k++) {
            double a=k*2*Math.PI/background.length;
            int x=Math.max(0,Math.min(width-1,cx+(int)Math.round(17*Math.cos(a))));
            int y=Math.max(0,Math.min(height-1,cy+(int)Math.round(17*Math.sin(a))));
            background[k]=gray[y*width+x];
        }
        Arrays.sort(background);
        float bg=(background[7]+background[8])*.5f;
        float threshold=Math.min(peak-5,Math.max(115,bg+.45f*Math.max(0,peak-bg)));
        Arrays.fill(visited,false);
        int first=0,last=0;
        int seed=(sy-cy+R)*SIDE+(sx-cx+R);
        queue[last++]=seed;visited[seed]=true;
        double far=0;
        while(first<last){
            int at=queue[first++],dx=at%SIDE-R,dy=at/SIDE-R;
            far=Math.max(far,Math.hypot(dx,dy));
            for(int yy=-1;yy<=1;yy++) for(int xx=-1;xx<=1;xx++){
                if(xx==0 && yy==0) continue;
                int nx=dx+xx,ny=dy+yy;
                if(nx*nx+ny*ny>R*R || nx< -R || nx>R || ny< -R || ny>R)continue;
                int x=cx+nx,y=cy+ny;
                if(x<0 || x>=width || y<0 || y>=height)continue;
                int j=(ny+R)*SIDE+(nx+R);
                if(visited[j])continue;
                visited[j]=true;
                if(gray[y*width+x]>=threshold) queue[last++]=j;
            }
        }
        // Restrict the visual size when a large white object is connected to the peak.
        if(last==0 || last>1100) return 4f;
        return (float)Math.max(2,Math.min(R,far+1));
    }
}
