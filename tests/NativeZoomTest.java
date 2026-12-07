package com.homecam.local;

public final class NativeZoomTest {
    private static void eq(double actual,double expected){if(Math.abs(actual-expected)>0.0001||!Double.isFinite(actual))throw new AssertionError(actual+" != "+expected);}
    public static void main(String[] args){
        NativeZoom z=new NativeZoom();
        z.zoom(2,0,0,0,0);eq(z.scale(),1);
        z.layout(1000,600,1000,562.5);
        z.zoom(2,750,300,750,300);eq(z.scale(),2);eq(z.x(),-250);eq(z.y(),0);
        z.pan(10000,-10000);eq(z.x(),500);eq(z.y(),-262.5);
        z.zoom(10,500,300,500,300);eq(z.scale(),5);
        z.zoom(0.001,500,300,500,300);eq(z.scale(),1);eq(z.x(),0);eq(z.y(),0);
        z.layout(1000,600,1200,600);z.pan(1000,1000);eq(z.x(),100);eq(z.y(),0);
        z.reset();z.zoom(2,500,300,550,320);eq(z.x(),50);eq(z.y(),20);
        z.layout(2000,1200,1200,600);eq(z.x(),50);eq(z.y(),0);
        z.zoom(Double.NaN,0,0,0,0);z.pan(Double.POSITIVE_INFINITY,0);eq(z.scale(),2);eq(z.x(),50);
        z.reset();eq(z.scale(),1);eq(z.x(),0);eq(z.y(),0);
        System.out.println("PASS: native zoom focal point, limits, fill, resize, reset and invalid inputs");
    }
}
