package com.homecam.local;

/** Fixed native video benchmark acceptance and monotonic decoder deltas. */
final class NativeBenchmarkPolicy {
    static int delta(int before,int after){return before>=0&&after>=before?after-before:-1;}
    static String result(int width,int height,long first,long elapsed,int rendered,long sampleMs){
        if((sampleMs!=4000&&sampleMs!=20000)||first<0||elapsed<first||elapsed-first<sampleMs-500||rendered<=0)return "failed";
        return width>=2304&&height>=1296?"pass":"resolution";
    }
}
