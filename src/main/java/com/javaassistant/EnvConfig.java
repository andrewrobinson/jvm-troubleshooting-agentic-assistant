package com.javaassistant;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Reads settings from {@code jtroubleshoot.env}, then from the environment. The file is looked up in the
 * application home the launcher passes, or in the current folder.
 */
public final class EnvConfig {

    private static final String ENV_FILE_NAME = "jtroubleshoot.env";

    private EnvConfig() {
    }

    public static String get(String key) {
        String value = readEnvFile().get(key);
        return value == null || value.isBlank() ? System.getenv(key) : value;
    }

    public static String getOrDefault(String key, String defaultValue) {
        String value = get(key);
        return value == null || value.isBlank() ? defaultValue : value;
    }

    public static int getIntOrDefault(String key, int defaultValue) {
        try {
            return Integer.parseInt(getOrDefault(key, "").trim());
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    static Path applicationHome() {
        return Path.of(System.getProperty("jtroubleshoot.home", ".")).toAbsolutePath().normalize();
    }

    private static Map<String, String> readEnvFile() {
        Path file = applicationHome().resolve(ENV_FILE_NAME);
        Map<String, String> values = new HashMap<>();
        if (!Files.exists(file)) {
            return values;
        }
        try {
            for (String rawLine : Files.readAllLines(file)) {
                String line = rawLine.trim();
                int equals = line.indexOf('=');
                if (!line.startsWith("#") && equals > 0) {
                    values.put(line.substring(0, equals).trim(), unquoted(line.substring(equals + 1).trim()));
                }
            }
        } catch (IOException exception) {
            System.err.println("Could not read " + file + ": " + exception.getMessage());
        }
        return values;
    }

    private static String unquoted(String value) {
        boolean quoted = value.length() >= 2
            && (value.startsWith("\"") && value.endsWith("\"") || value.startsWith("'") && value.endsWith("'"));
        return quoted ? value.substring(1, value.length() - 1) : value;
    }
}
