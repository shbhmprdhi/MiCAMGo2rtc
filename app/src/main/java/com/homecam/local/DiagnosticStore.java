package com.homecam.local;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Bounded atomic app-private snapshots of sanitized events only. */
final class DiagnosticStore {
    static final int MAX_LINE = 512;
    static final int MAX_BYTES = 1024 * 1024;
    static void append(ArrayDeque<String> lines, String line, int limit) {
        if (line.length() > MAX_LINE || line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) return;
        while (lines.size() >= limit) lines.removeFirst();
        lines.addLast(line);
    }
    static ArrayDeque<String> read(File file, int limit) throws IOException {
        ArrayDeque<String> result = new ArrayDeque<>();
        if (!file.exists()) return result;
        if (file.length() > MAX_BYTES) throw new IOException("oversize history");
        for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8))
            append(result, line, limit);
        return result;
    }
    static void write(File file, List<String> lines) throws IOException {
        File temp = new File(file.getParentFile(), file.getName() + ".tmp");
        byte[] data = String.join("\n", lines).getBytes(StandardCharsets.UTF_8);
        if (data.length > MAX_BYTES) throw new IOException("oversize history");
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(temp)) {
            out.write(data);
            out.getFD().sync();
        }
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}

/** Fixed-schema, bounded startup measurements; never stores camera or endpoint identity. */
final class StartupHistory {
    static final int LIMIT = 10;
    static final class Sample {
        final String version, utc, kind;
        String status = "pending";
        boolean warmed;
        long shellMs=-1, vaultReadMs=-1, vaultPrepareMs=-1, spawnMs=-1, vaultConnectMs=-1,
            launchMs=-1, readinessMs=-1, webMs=-1, overlapMs=-1, dashboardMs=-1, firstMs=-1, allMs=-1;
        int expected=-1;
        Sample(String version, String utc, String kind) {
            this.version=version; this.utc=utc; this.kind=kind;
        }
        String encode() {
            return version+" "+utc+" "+kind+" "+status+" "+warmed+" "+shellMs+" "+vaultReadMs+
                " "+vaultPrepareMs+" "+spawnMs+" "+vaultConnectMs+" "+launchMs+" "+readinessMs+
                " "+webMs+" "+overlapMs+" "+dashboardMs+" "+firstMs+" "+allMs+" "+expected;
        }
    }
    private final ArrayList<String[]> rows = new ArrayList<>();
    private static String[] parse(String row) {
        if (row == null || row.length() > 384) return null;
        String[] p=row.split(" ",-1);
        if(p.length!=18 || !p[0].matches("[0-9A-Za-z.-]{1,48}") ||
            !p[1].matches("[0-9TZ:.-]{20,35}") || !p[2].matches("fresh-engine|existing-engine|retry") ||
            !p[3].matches("pending|complete|empty|incomplete") || !p[4].matches("true|false")) return null;
        try {
            Instant.parse(p[1]);
            for(int i=5;i<18;i++) {
                if(!p[i].matches("-1|[0-9]{1,6}")) return null;
                long v=Long.parseLong(p[i]);
                if(v < -1 || v > (i==17?16:600000)) return null;
            }
            long dashboard=Long.parseLong(p[14]), first=Long.parseLong(p[15]), all=Long.parseLong(p[16]);
            int expected=Integer.parseInt(p[17]);
            if(first>=0 && (dashboard<0 || first<dashboard || expected<=0)) return null;
            if(all>=0 && (dashboard<0 || all<dashboard || (first>=0 && all<first) || expected<=0)) return null;
            if(p[3].equals("complete") != (all>=0)) return null;
            if(p[3].equals("empty") != (expected==0)) return null;
        } catch(RuntimeException e) { return null; }
        return p;
    }
    void accept(String row) {
        String[] p=parse(row);
        if(p==null) return;
        // One row per Activity; repeated checkpoints replace, never add samples.
        rows.removeIf(old -> (old[0].equals(p[0]) && old[1].equals(p[1])) || !old[2].equals("fresh-engine"));
        rows.add(p);
        int cold=0;
        for(int i=rows.size()-1;i>=0;i--) if(rows.get(i)[2].equals("fresh-engine") && ++cold>LIMIT) rows.remove(i);
    }
    ArrayList<String> snapshot() {
        ArrayList<String> result=new ArrayList<>();
        for(String[] p:rows) result.add(String.join(" ",p));
        return result;
    }
    void clear(){rows.clear();}
    private static String metric(String[] p,int i) { return p[i].equals("-1")?"unavailable":p[i]+" ms"; }
    private static String summary(ArrayList<Long> values) {
        if(values.isEmpty()) return "n=0";
        Collections.sort(values);
        int n=values.size();
        double median=(values.get((n-1)/2)+values.get(n/2))/2.0;
        return "n="+n+" median "+median+" ms max "+values.get(n-1)+" ms";
    }
    String report(String version) {
        StringBuilder out=new StringBuilder("Latest startup performance (Activity start; -1/unavailable = not measured)\n");
        if(rows.isEmpty()) return out.append("Not recorded.\n").toString();
        String[] p=rows.get(rows.size()-1);
        out.append(p[1]).append(" [").append(p[0]).append("] ").append(p[2]).append(" ").append(p[3]).append('\n');
        String[] labels={"Native shell first draw","Vault read/decrypt (includes file/Keystore)","Vault preparation (includes read/migration)",
            "Engine process spawn","Vault socket connect/ACK","Engine launch total (includes vault/spawn/ACK)",
            "Engine readiness probes","WebView construction/settings","WebView/engine overlap",
            "Dashboard ready","First initial camera frame","All initial cameras first frames"};
        for(int i=0;i<labels.length;i++) out.append(labels[i]).append(": ").append(metric(p,i+5)).append('\n');
        out.append("Prepared WebView reused: ").append(p[4]).append("\nInitial cameras: ").append(p[17]).append('\n');
        out.append("\nLast up to 10 fresh-engine Activity starts (version-labelled; not proof of process-cold launch)\n");
        ArrayList<Long> first=new ArrayList<>(),all=new ArrayList<>();
        int count=0, firstUnder=0, allUnder=0, completed=0;
        for(String[] q:rows) {
            if(!q[2].equals("fresh-engine"))continue;
            long a=Long.parseLong(q[15]), b=Long.parseLong(q[16]);
            if(q[0].equals(version)) {
                count++;
                if(a>=0){first.add(a);if(a<1000)firstUnder++;}
                if(b>=0){all.add(b);if(b<1000)allUnder++;}
                if(q[3].equals("complete"))completed++;
            }
            out.append(q[1]).append(" [").append(q[0]).append("] ").append(q[3])
                .append(" first ").append(metric(q,15)).append(" all ").append(metric(q,16))
                .append(" cameras ").append(q[17]).append('\n');
            out.append("  Shell ").append(metric(q,5)).append("; vault read ").append(metric(q,6))
                .append("; vault prep ").append(metric(q,7)).append("; spawn ").append(metric(q,8))
                .append("; vault ACK ").append(metric(q,9)).append("; launch ").append(metric(q,10))
                .append("; readiness ").append(metric(q,11)).append("; WebView ").append(metric(q,12))
                .append("; overlap ").append(metric(q,13)).append("; reused ").append(q[4])
                .append("; dashboard ").append(metric(q,14)).append('\n');
        }
        out.append("Current-version statistics only (including incomplete/empty starts in denominator)\n")
            .append("Retained starts: ").append(count).append("\nFirst frame: ").append(summary(first))
            .append("\nAll frames: ").append(summary(all))
            .append("\nFirst under 1 s: ").append(firstUnder).append('/').append(count)
            .append("\nAll under 1 s: ").append(allUnder).append('/').append(count)
            .append("\nComplete: ").append(completed).append('/').append(count).append('\n');
        return out.toString();
    }
}
