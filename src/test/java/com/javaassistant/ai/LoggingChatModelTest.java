package com.javaassistant.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LoggingChatModelTest {

    private static final String TIMESTAMP = "\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3}";

    private static final ChatResponse CANNED_RESPONSE = ChatResponse.builder()
        .aiMessage(AiMessage.from("Summary:\nThe heap is full."))
        .finishReason(FinishReason.STOP)
        .tokenUsage(new TokenUsage(120, 30))
        .build();

    private static final ChatModel FAKE_MODEL = new ChatModel() {
        @Override
        public ChatResponse doChat(ChatRequest request) {
            return CANNED_RESPONSE;
        }
    };

    private static final SystemMessage SYSTEM = SystemMessage.from("You are a GC specialist.");
    private static final UserMessage USER = UserMessage.from("Analyze this GC log.");
    private static final AiMessage TOOL_CALL = AiMessage.from(List.of(ToolExecutionRequest.builder()
        .id("call-1")
        .name("fetchGcContext")
        .arguments("{\"selectorQuery\":\"gcId=45\"}")
        .build()));
    private static final ToolExecutionResultMessage TOOL_RESULT =
        ToolExecutionResultMessage.from("call-1", "fetchGcContext", "GC(45) Pause Full 1023M->1023M");

    @Test
    void logsTimestampedSendAndReceiveLinesWithQuotedText(@TempDir Path tempDir) throws Exception {
        Path logFile = tempDir.resolve("logs").resolve("model-exchanges.log");

        try (LoggingChatModel model = LoggingChatModel.wrap(FAKE_MODEL, ModelTrafficLog.open(logFile), "Test", "fake-model")) {
            ChatResponse response = model.chat(ChatRequest.builder().messages(SYSTEM, USER).build());
            assertSame(CANNED_RESPONSE, response);
        }

        String log = Files.readString(logFile, StandardCharsets.UTF_8);
        assertMatches(log, TIMESTAMP + "  RUN STARTED  Test / fake-model");
        assertMatches(log, TIMESTAMP + "  SENDING TO LLM  exchange 1 \\| Test / fake-model \\| 2 messages");
        assertTrue(log.contains("message 1, SYSTEM:\n\"\"\"\nYou are a GC specialist.\n\"\"\""), log);
        assertTrue(log.contains("message 2, USER:\n\"\"\"\nAnalyze this GC log.\n\"\"\""), log);
        assertMatches(log, TIMESTAMP + "  RECEIVED FROM LLM  exchange 1 \\| LLM INTERPRETATION \\| after \\d+ ms \\| finish: STOP \\| tokens in: 120, out: 30");
        assertTrue(log.contains("text:\n\"\"\"\nSummary:\nThe heap is full.\n\"\"\""), log);
    }

    @Test
    void namesMessagesAlreadySentInsteadOfRepeatingThem(@TempDir Path tempDir) throws Exception {
        Path logFile = tempDir.resolve("model-exchanges.log");

        try (LoggingChatModel model = LoggingChatModel.wrap(FAKE_MODEL, ModelTrafficLog.open(logFile), "Test", "fake-model")) {
            model.chat(ChatRequest.builder().messages(SYSTEM, USER).build());
            model.chat(ChatRequest.builder().messages(SYSTEM, USER, TOOL_CALL, TOOL_RESULT).build());
        }

        String log = Files.readString(logFile, StandardCharsets.UTF_8);
        assertEquals(1, count(log, "You are a GC specialist."), log);
        assertTrue(log.contains("message 1, SYSTEM: same as sent in exchange 1"), log);
        assertTrue(log.contains("message 2, USER: same as sent in exchange 1"), log);
        assertTrue(log.contains("message 3, AI:\ntool call: fetchGcContext {\"selectorQuery\":\"gcId=45\"}"), log);
        assertTrue(log.contains("message 4, TOOL RESULT from fetchGcContext:\n\"\"\"\nGC(45) Pause Full 1023M->1023M\n\"\"\""), log);
    }

    @Test
    void appendsLaterRunsToTheSameFile(@TempDir Path tempDir) throws Exception {
        Path logFile = tempDir.resolve("model-exchanges.log");
        ChatRequest request = ChatRequest.builder().messages(UserMessage.from("Hello")).build();

        try (LoggingChatModel first = LoggingChatModel.wrap(FAKE_MODEL, ModelTrafficLog.open(logFile), "Test", "fake-model")) {
            first.chat(request);
        }
        try (LoggingChatModel second = LoggingChatModel.wrap(FAKE_MODEL, ModelTrafficLog.open(logFile), "Test", "fake-model")) {
            second.chat(request);
        }

        String log = Files.readString(logFile, StandardCharsets.UTF_8);
        assertEquals(2, count(log, "RUN STARTED"), log);
    }

    private static void assertMatches(String log, String regex) {
        assertTrue(Pattern.compile(regex).matcher(log).find(), "No line matches " + regex + " in:\n" + log);
    }

    private static int count(String text, String part) {
        return text.split(Pattern.quote(part), -1).length - 1;
    }
}
