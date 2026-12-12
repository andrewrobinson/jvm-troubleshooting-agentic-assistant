package com.javaassistant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.javaassistant.ai.LoggingChatModel;
import com.javaassistant.ai.ModelTrafficLog;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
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
            answer = SupportBot.coordinator(model, SAMPLES, errorCodes(), true, new PrintStream(steps)).invoke("Why do requests fail?");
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

    /** The log agent is asked twice. With memory, its second call includes the first; without, it starts afresh. */
    @Test
    void agentMemoryCarriesAnAgentsEarlierAnswerIntoItsNextCall() throws Exception {
        assertEquals(List.of(2, 4), messagesSentToTheLogAgent(true));
        assertEquals(List.of(2, 2), messagesSentToTheLogAgent(false));
    }

    private static List<Integer> messagesSentToTheLogAgent(boolean agentMemory) throws Exception {
        List<Integer> sizes = new ArrayList<>();
        Deque<AiMessage> replies = new ArrayDeque<>(List.of(
            AiMessage.from("{\"agentName\": \"logAgent\", \"arguments\": {\"logQuestion\": \"Any errors?\"}}"),
            AiMessage.from("Three errors."),
            AiMessage.from("{\"agentName\": \"logAgent\", \"arguments\": {\"logQuestion\": \"Any warnings?\"}}"),
            AiMessage.from("Three warnings."),
            AiMessage.from("{\"agentName\": \"done\", \"arguments\": {\"response\": \"Done.\"}}")
        ));
        ChatModel scripted = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                if (request.toolSpecifications() != null && !request.toolSpecifications().isEmpty()) {
                    sizes.add(request.messages().size());
                }
                return ChatResponse.builder().aiMessage(replies.removeFirst()).build();
            }
        };
        SupportBot.coordinator(scripted, SAMPLES, errorCodes(), agentMemory, new PrintStream(new ByteArrayOutputStream()))
            .invoke("What is in the log?");
        return sizes;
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
    void anErrorCodeIsFoundByRegexWhereverItIsWritten() throws Exception {
        ErrorCodeTools tools = errorCodes();
        assertTrue(tools.lookupErrorCode("[db-2104]").startsWith("DB-2104 (WARN, database): Connection not returned to the pool"));
        assertTrue(tools.lookupErrorCode("what is ORD-5031?").startsWith("ORD-5031"));
        assertTrue(tools.lookupErrorCode("XYZ-1").startsWith("There is no error code"));
    }

    @Test
    void searchErrorCodesReturnsOnlyEntriesCloseEnoughInMeaning() throws Exception {
        ErrorCodeTools tools = errorCodes();
        String found = tools.searchErrorCodes("a connection that is never closed");
        assertTrue(found.startsWith("Catalogue entries closest to"), found);
        assertTrue(found.lines().skip(1).findFirst().orElseThrow().startsWith("DB-2104"), found);
        assertTrue(found.endsWith("Closeness: 1.00"), found);
        assertEquals(5, found.lines().count(), "only DB-2104 is close enough: " + found);
        assertTrue(tools.searchErrorCodes("zebra").startsWith("No error code is close to"));
    }

    @Test
    void searchErrorCodesTellsTheLlmWhenTheEmbeddingModelIsMissing() throws Exception {
        EmbeddingModel missing = segments -> {
            throw new IllegalStateException("model \"nomic-embed-text\" not found");
        };
        String result = new ErrorCodeTools(SAMPLES.resolve("error-codes.json"), missing, 0.7).searchErrorCodes("leak");
        assertTrue(result.startsWith("Searching by description is not available"), result);
    }

    @Test
    void toolsExplainAnArgumentThatMatchesNothing() throws Exception {
        assertTrue(new LogTools(SAMPLES.resolve("app.log")).searchLogs("no such text").startsWith("No log line matches"));
        assertTrue(new MetricsTools(SAMPLES.resolve("metrics.csv")).getMetric("disk").contains("Available: request_latency_ms"));
    }

    /**
     * The catalogue with a fake embedding model: one direction each for "never closed", "heap" and "payment",
     * one shared by catalogue entries that mention none of them, and one for any other text.
     */
    private static ErrorCodeTools errorCodes() throws Exception {
        EmbeddingModel fake = segments -> Response.from(segments.stream().map(segment -> {
            String text = segment.text().toLowerCase(Locale.ROOT);
            float closed = text.contains("never closed") ? 1 : 0;
            float heap = text.contains("heap") ? 1 : 0;
            float payment = text.contains("payment") ? 1 : 0;
            boolean none = closed + heap + payment == 0;
            boolean entry = text.startsWith("search_document:");
            return Embedding.from(new float[] {closed, heap, payment, none && entry ? 1 : 0, none && !entry ? 1 : 0});
        }).toList());
        return new ErrorCodeTools(SAMPLES.resolve("error-codes.json"), fake, 0.7);
    }

    private static AiMessage toolCall(String tool, String arguments) {
        return AiMessage.from(List.of(ToolExecutionRequest.builder().id("1").name(tool).arguments(arguments).build()));
    }
}
