package com.javaassistant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.javaassistant.ai.LoggingChatModel;
import com.javaassistant.ai.ModelTrafficLog;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SupportBotTest {

    private static final Path SAMPLES = Path.of("samples");

    /** The whole bot, with scripted replies in place of the LLM. */
    @Test
    void theCoordinatorUsesBothAgentsAndTheirTools(@TempDir Path folder) throws Exception {
        List<String> toolResults = new ArrayList<>();
        Deque<AiMessage> replies = new ArrayDeque<>(List.of(
            AiMessage.from("{\"agentName\": \"logAgent\", \"arguments\": {\"logQuestion\": \"Any errors?\"}}"),
            toolCall("searchLogs", "{\"text\": \"ERROR\"}"),
            AiMessage.from("Connections run out."),
            AiMessage.from("{\"agentName\": \"metricsAgent\", \"arguments\": {\"metricsQuestion\": \"Is the pool full?\"}}"),
            toolCall("getMetric", "{\"name\": \"db_connections_in_use\"}"),
            AiMessage.from("10 of 10 are in use."),
            AiMessage.from("{\"agentName\": \"done\", \"arguments\": {\"response\": \"The pool is full.\"}}")
        ));
        ChatModel scripted = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                if (request.messages().getLast() instanceof ToolExecutionResultMessage result) {
                    toolResults.add(result.text());
                }
                return ChatResponse.builder().aiMessage(replies.removeFirst()).build();
            }
        };
        ByteArrayOutputStream steps = new ByteArrayOutputStream();
        Path logFile = folder.resolve("model.log");

        String answer;
        try (LoggingChatModel model = LoggingChatModel.wrap(scripted, ModelTrafficLog.open(logFile), "Test", "fake-model")) {
            answer = SupportBot.coordinator(model, SAMPLES, new PrintStream(steps)).invoke("Why do requests fail?");
        }

        assertEquals("The pool is full.", answer);
        assertTrue(toolResults.get(0).contains("Connection is not available"), toolResults.toString());
        assertEquals("db_connections_in_use: 14:00=2 14:02=3 14:04=7 14:06=10 14:08=10", toolResults.get(1));
        assertTrue(steps.toString().contains("LLM   calls tool getMetric"), steps.toString());

        String log = Files.readString(logFile);
        assertEquals(3, log.split("\\| LLM CHOSE THE NEXT STEP").length - 1, log);
        assertEquals(2, log.split("YES  Every tool result the LLM received is exactly what Java produced").length - 1, log);
        assertEquals(2, log.split("YES  Java ran only tools the LLM had asked for").length - 1, log);
    }

    @Test
    void toolsExplainAnArgumentThatMatchesNothing() throws Exception {
        assertTrue(new LogTools(SAMPLES.resolve("app.log")).searchLogs("no such text").startsWith("No log line contains"));
        assertTrue(new MetricsTools(SAMPLES.resolve("metrics.csv")).getMetric("disk").contains("Available: request_latency_ms"));
    }

    private static AiMessage toolCall(String tool, String arguments) {
        return AiMessage.from(List.of(ToolExecutionRequest.builder().id("1").name(tool).arguments(arguments).build()));
    }
}
