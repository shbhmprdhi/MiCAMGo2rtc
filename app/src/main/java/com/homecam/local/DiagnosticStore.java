package com.homecam.local;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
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
