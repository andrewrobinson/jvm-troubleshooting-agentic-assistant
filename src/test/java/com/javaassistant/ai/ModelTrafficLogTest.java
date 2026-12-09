package com.javaassistant.ai;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModelTrafficLogTest {

    @Test
    void formatsAnHttpRequestWithATimestampAndAPrettyPrintedJsonBody() {
        String formatted = ModelTrafficLog.formatHttpMessage(
            "HTTP request:\n- method: POST\n- url: http://localhost:11434/api/chat\n- headers: [Content-Type: application/json]\n"
                + "- body: {\"model\":\"llama3.2\",\"options\":{\"num_ctx\":16384}}\n"
        );

        assertTrue(Pattern.compile("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3}  HTTP REQUEST\n").matcher(formatted).find(), formatted);
        assertTrue(formatted.contains("\"\"\"\n- method: POST\n- url: http://localhost:11434/api/chat\n"), formatted);
        assertTrue(formatted.contains("- body:\n{\n  \"model\" : \"llama3.2\",\n  \"options\" : {\n    \"num_ctx\" : 16384\n  }\n}\n\"\"\""), formatted);
    }

    @Test
    void keepsABodyThatIsNotJsonAsItIs() {
        String formatted = ModelTrafficLog.formatHttpMessage("HTTP response:\n- status code: 500\n- body: upstream failed\n");

        assertTrue(formatted.contains("  HTTP RESPONSE\n"), formatted);
        assertTrue(formatted.contains("- body:\nupstream failed\n\"\"\""), formatted);
    }

    @Test
    void theHttpLoggerWritesLangChain4jStyleMessagesToTheFile(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("model.log");

        try (ModelTrafficLog log = ModelTrafficLog.open(file)) {
            log.httpLogger().info("HTTP response:\n- status code: {}\n- body: {}\n", 200, "{\"done\":true}");
        }

        String content = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(content.contains("  HTTP RESPONSE\n\"\"\"\n- status code: 200\n- body:\n{\n  \"done\" : true\n}\n\"\"\""), content);
    }

    @Test
    void providersOnlyGetAnHttpLoggerWhileATargetIsSet(@TempDir Path tempDir) throws Exception {
        assertNull(ModelTrafficLog.httpLoggerOrNull());
        try (ModelTrafficLog log = ModelTrafficLog.open(tempDir.resolve("model.log"))) {
            ModelTrafficLog.setHttpTarget(log);
            try {
                assertNotNull(ModelTrafficLog.httpLoggerOrNull());
            } finally {
                ModelTrafficLog.setHttpTarget(null);
            }
            assertNull(ModelTrafficLog.httpLoggerOrNull());
        }
    }
}
