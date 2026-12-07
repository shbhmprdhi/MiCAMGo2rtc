package com.homecam.local;

/** Fixed native video benchmark acceptance and monotonic decoder deltas. */
final class NativeBenchmarkPolicy {
    static int delta(int before,int after){return before>=0&&after>=before?after-before:-1;}
    static String result(int width,int height,long first,long elapsed,int rendered){
        if(first<0||elapsed<first||elapsed-first<3500||rendered<=0)return "failed";
        return width>=2304&&height>=1296?"pass":"resolution";
    }
}
