package com.homecam.local;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Pure bounded copy and readback digest; no media parsing or processing. */
final class RdtSampleCopy {
    static final long LIMIT = 16L << 20;
    static final class Fingerprint {
        final long bytes;
        final byte[] digest;
        Fingerprint(long bytes, byte[] digest) { this.bytes = bytes; this.digest = digest; }
        boolean matches(Fingerprint other) {
            return other != null && bytes == other.bytes && MessageDigest.isEqual(digest, other.digest);
        }
    }
    static Fingerprint read(InputStream in, OutputStream out) throws IOException {
        final MessageDigest sha;
        try { sha = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IOException("SHA-256 unavailable", e); }
        byte[] buffer = new byte[64 * 1024];
        long count = 0;
        for (;;) {
            int n = in.read(buffer);
            if (n == -1) break;
            if (n <= 0 || count + n > LIMIT) throw new IOException("Sample size invalid");
            if (out != null) out.write(buffer, 0, n);
            sha.update(buffer, 0, n);
            count += n;
        }
        if (count == 0) throw new IOException("Empty sample");
        if (out != null) out.flush();
        return new Fingerprint(count, sha.digest());
    }
    private RdtSampleCopy() {}
}
