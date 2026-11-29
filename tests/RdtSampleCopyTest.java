package com.homecam.local;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.util.Arrays;

public class RdtSampleCopyTest {
    public static void main(String[] args) throws Exception {
        byte[] original = new byte[13062010];
        for (int i=0;i<original.length;i++) original[i]=(byte)(i*31);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        RdtSampleCopy.Fingerprint a = RdtSampleCopy.read(new ByteArrayInputStream(original), out);
        if (!Arrays.equals(original,out.toByteArray()) || a.bytes != original.length) throw new AssertionError("Copy changed bytes");
        if (!a.matches(RdtSampleCopy.read(new ByteArrayInputStream(out.toByteArray()),null))) throw new AssertionError("Readback mismatch");
        original[4]^=1;
        if (a.matches(RdtSampleCopy.read(new ByteArrayInputStream(original),null))) throw new AssertionError("Corruption accepted");
        try { RdtSampleCopy.read(new ByteArrayInputStream(new byte[0]),null); throw new AssertionError("Empty accepted"); }
        catch (IOException expected) {}
        try {
            RdtSampleCopy.read(new InputStream() {
                long remaining=RdtSampleCopy.LIMIT+1;
                public int read(){return remaining-- > 0 ? 0 : -1;}
                public int read(byte[] b,int off,int len){
                    if(remaining<=0)return -1;
                    int n=(int)Math.min(remaining,len);remaining-=n;return n;
                }
            },null);
            throw new AssertionError("Oversize accepted");
        } catch (IOException expected) {}
        System.out.println("RDT bounded sample copy, readback and corruption tests passed");
    }
}
