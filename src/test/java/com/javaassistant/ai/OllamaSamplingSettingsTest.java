package com.javaassistant.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class OllamaSamplingSettingsTest {

    @Test
    void temperatureKeepsItsDefaultUnlessSet() {
        // jtroubleshoot.env and the environment don't set OLLAMA_TEMPERATURE when the tests run.
        assertEquals(0.2, OllamaChatModelProvider.resolveTemperature(0.2));
    }
}
