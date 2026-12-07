package com.homecam.local;

/** Pure viewport geometry; no player, connection or Android dependencies. */
final class NativeZoom {
    private double viewWidth, viewHeight, baseWidth, baseHeight;
    private double scale=1, x, y;
    double scale(){return scale;}
    double x(){return x;}
    double y(){return y;}
    void layout(double vw,double vh,double bw,double bh){
        viewWidth=positive(vw);viewHeight=positive(vh);baseWidth=positive(bw);baseHeight=positive(bh);
        clamp();
    }
    void reset(){scale=1;x=0;y=0;}
    void pan(double dx,double dy){
        if(!ready()||!Double.isFinite(dx)||!Double.isFinite(dy))return;
        x+=dx;y+=dy;clamp();
    }
    void zoom(double factor,double oldX,double oldY,double newX,double newY){
        if(!ready()||!Double.isFinite(factor)||factor<=0||!Double.isFinite(oldX)||!Double.isFinite(oldY)||!Double.isFinite(newX)||!Double.isFinite(newY))return;
        double next=Math.max(1,Math.min(5,scale*factor));
        double ratio=next/scale;
        x=newX-viewWidth/2-(oldX-viewWidth/2-x)*ratio;
        y=newY-viewHeight/2-(oldY-viewHeight/2-y)*ratio;
        scale=next;clamp();
    }
    private boolean ready(){return viewWidth>0&&viewHeight>0&&baseWidth>0&&baseHeight>0;}
    private static double positive(double v){return Double.isFinite(v)&&v>0?v:0;}
    private void clamp(){
        if(!ready()){x=y=0;return;}
        x=bound(x,Math.max(0,(baseWidth*scale-viewWidth)/2));
        y=bound(y,Math.max(0,(baseHeight*scale-viewHeight)/2));
    }
    private static double bound(double v,double limit){return Double.isFinite(v)?Math.max(-limit,Math.min(limit,v)):0;}
}
