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
            toolCall("searchLogs", "{\"pattern\": \"ERROR\"}"),
            toolCall("lookupErrorCode", "{\"code\": \"ORD-5031\"}"),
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
        assertTrue(toolResults.get(0).endsWith("Error codes in these lines: ORD-5031"), toolResults.toString());
        assertTrue(toolResults.get(1).startsWith("ORD-5031 (ERROR, orders-service): Connection pool exhausted"), toolResults.toString());
        assertEquals("db_connections_in_use: 14:00=2 14:02=3 14:04=7 14:06=10 14:08=10", toolResults.get(2));
        assertTrue(steps.toString().contains("LLM   calls tool getMetric"), steps.toString());

        String log = Files.readString(logFile);
        assertEquals(3, log.split("\\| LLM CHOSE THE NEXT STEP").length - 1, log);
        assertEquals(2, log.split("YES  Every tool result the LLM received is exactly what Java produced").length - 1, log);
        assertEquals(2, log.split("YES  Java ran only tools the LLM had asked for").length - 1, log);
    }

    @Test
    void searchLogsTakesARegularExpressionAndListsTheErrorCodes() throws Exception {
        LogTools tools = new LogTools(SAMPLES.resolve("app.log"));
        String warnings = tools.searchLogs("did not close|slow request");
        assertEquals(4, warnings.lines().count(), warnings);
        assertTrue(warnings.endsWith("Error codes in these lines: DB-2104, ORD-3002"), warnings);
        assertTrue(tools.searchLogs("timed out after \\d+ms").contains("ORD-5031"));
        assertTrue(tools.searchLogs("[ORD-5031").contains("ORD-5031"), "an invalid regex is searched as plain text");
    }

    @Test
    void errorCodesCanBeLookedUpOrFoundByDescription() throws Exception {
        ErrorCodeTools tools = new ErrorCodeTools(SAMPLES.resolve("error-codes.json"));
        assertTrue(tools.lookupErrorCode("[db-2104]").startsWith("DB-2104 (WARN, database): Connection not returned to the pool"));
        assertTrue(tools.lookupErrorCode("XYZ-1").startsWith("There is no error code"));
        String found = tools.searchErrorCodes("connection leak in the pool");
        assertTrue(found.startsWith("DB-2104"), found);
        assertTrue(tools.searchErrorCodes("zebra").startsWith("No error code matches"));
    }

    @Test
    void toolsExplainAnArgumentThatMatchesNothing() throws Exception {
        assertTrue(new LogTools(SAMPLES.resolve("app.log")).searchLogs("no such text").startsWith("No log line matches"));
        assertTrue(new MetricsTools(SAMPLES.resolve("metrics.csv")).getMetric("disk").contains("Available: request_latency_ms"));
    }

    private static AiMessage toolCall(String tool, String arguments) {
        return AiMessage.from(List.of(ToolExecutionRequest.builder().id("1").name(tool).arguments(arguments).build()));
    }
}
