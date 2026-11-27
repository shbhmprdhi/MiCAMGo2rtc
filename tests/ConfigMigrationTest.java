package com.homecam.local;
import java.io.File;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;

public class ConfigMigrationTest {
    public static void main(String[] args) throws Exception {
        File path = new File(args[0]);
        String token = "xiaomi:\n  \"1234567890\": \"V1:synthetic-test-token\"\n";
        Files.write(path.toPath(), ("streams: {}\n"+token).getBytes(StandardCharsets.UTF_8));
        ConfigMigration.prepare(path);
        String migrated = new String(Files.readAllBytes(path.toPath()), StandardCharsets.UTF_8);
        if (!migrated.equals(token)) throw new AssertionError("Migration must preserve token and remove empty streams map");
        ConfigMigration.prepare(path);
        if (!new String(Files.readAllBytes(path.toPath()), StandardCharsets.UTF_8).equals(token)) throw new AssertionError("Migration not idempotent");
        File fresh = new File(path.getParentFile(),"fresh.yaml");
        Files.deleteIfExists(fresh.toPath());
        ConfigMigration.prepare(fresh);
        if (new String(Files.readAllBytes(fresh.toPath()), StandardCharsets.UTF_8).contains("streams: {}")) throw new AssertionError("Fresh config contains invalid placeholder");
        System.out.println("PASS: migration preserves login and supports fresh configuration");
    }
}
