package com.homecam.local;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

final class ConfigMigration {
    static void prepare(File config) throws IOException {
        Path path = config.toPath();
        if (!Files.exists(path)) {
            Files.write(path, "# HomeCam private configuration\n".getBytes(StandardCharsets.UTF_8));
            return;
        }
        String previous = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
        // go2rtc's line-based YAML patcher cannot append children to an inline empty map.
        // Remove only that exact legacy top-level placeholder; preserve saved Xiaomi tokens.
        String fixed = previous.replaceAll("(?m)^streams:[ \\t]*\\{[ \\t]*\\}[ \\t]*(?:\\r?\\n|$)", "");
        if (!fixed.equals(previous)) {
            Path tmp = Files.createTempFile(path.getParent(), "homecam-config-", ".tmp");
            try {
                Files.write(tmp, fixed.getBytes(StandardCharsets.UTF_8));
                Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tmp);
            }
        }
    }
}
