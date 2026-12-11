package com.javaassistant;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EnvConfigTest {

    @TempDir
    Path home;

    @AfterEach
    void clearHome() {
        System.clearProperty("jtroubleshoot.home");
    }

    @Test
    void readsTheEnvFileInTheApplicationHome() throws Exception {
        Files.writeString(home.resolve("jtroubleshoot.env"), """
            # SETTING_A=commented out
            SETTING_A = "quoted value"
            SETTING_B=12
            SETTING_C=twelve
            """);
        System.setProperty("jtroubleshoot.home", home.toString());

        assertEquals("quoted value", EnvConfig.get("SETTING_A"));
        assertEquals(12, EnvConfig.getIntOrDefault("SETTING_B", 1));
        assertEquals(1, EnvConfig.getIntOrDefault("SETTING_C", 1));
    }

    @Test
    void usesTheDefaultWhenThereIsNoEnvFile() {
        System.setProperty("jtroubleshoot.home", home.toString());

        assertEquals("fallback", EnvConfig.getOrDefault("SETTING_THAT_DOES_NOT_EXIST", "fallback"));
    }
}
