package com.javaassistant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.javaassistant.ai.LoggingChatModel;
import com.javaassistant.ai.ModelTrafficLog;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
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
import java.util.Set;
import java.util.TreeSet;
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
            answer = SupportBot.coordinator(model, sampleLog(), sampleMetrics(), errorCodes(), SupportBot.Settings.DEFAULT, "", new PrintStream(steps)).invoke("Why do requests fail?");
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
        SupportBot.Settings settings = new SupportBot.Settings(agentMemory, true, false, false);
        SupportBot.coordinator(scripted, sampleLog(), sampleMetrics(), errorCodes(), settings, "", new PrintStream(new ByteArrayOutputStream()))
            .invoke("What is in the log?");
        return sizes;
    }

    /** With the default settings, the log agent's system message is the text it had as an annotation. */
    @Test
    void theDefaultLogAgentInstructionsAreUnchanged() {
        assertEquals("""
            You investigate the log of orders-service. Use the searchLogs tool to read it; never guess what it says.
            The lines do not repeat the service name, so search for levels or words, such as WARN|ERROR.
            When the log shows error codes, use lookupErrorCode to find out what they mean. When you do not know
            the code, use searchErrorCodes with a few words about the problem.
            Answer in at most four sentences: quote the log lines that matter and explain their error codes.
            """, SupportBot.logAgentInstructions(SupportBot.Settings.DEFAULT));
    }

    /** E3a takes searchErrorCodes away and E3c adds findProblems; the system message names only the tools there are. */
    @Test
    void theSettingsChooseTheLogAgentsTools() throws Exception {
        assertEquals(Set.of("searchLogs", "lookupErrorCode", "searchErrorCodes"), logAgentTools(SupportBot.Settings.DEFAULT));
        assertEquals(Set.of("searchLogs", "lookupErrorCode"), logAgentTools(new SupportBot.Settings(true, false, false, false)));
        assertEquals(Set.of("searchLogs", "lookupErrorCode", "searchErrorCodes", "findProblems"),
            logAgentTools(new SupportBot.Settings(true, true, false, true)));
    }

    private static Set<String> logAgentTools(SupportBot.Settings settings) throws Exception {
        Set<String> tools = new TreeSet<>();
        Deque<AiMessage> replies = new ArrayDeque<>(List.of(
            AiMessage.from("{\"agentName\": \"logAgent\", \"arguments\": {\"logQuestion\": \"Any errors?\"}}"),
            AiMessage.from("Three errors."),
            AiMessage.from("{\"agentName\": \"done\", \"arguments\": {\"response\": \"Done.\"}}")
        ));
        ChatModel scripted = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                if (request.toolSpecifications() != null && !request.toolSpecifications().isEmpty()) {
                    request.toolSpecifications().stream().map(ToolSpecification::name).forEach(tools::add);
                    String instructions = ((SystemMessage) request.messages().getFirst()).text();
                    assertEquals(SupportBot.logAgentInstructions(settings), instructions);
                    for (String tool : List.of("searchErrorCodes", "findProblems")) {
                        assertEquals(tools.contains(tool), instructions.contains(tool), tool + " in " + instructions);
                    }
                }
                return ChatResponse.builder().aiMessage(replies.removeFirst()).build();
            }
        };
        SupportBot.coordinator(scripted, sampleLog(), sampleMetrics(), errorCodes(), settings, "", new PrintStream(new ByteArrayOutputStream()))
            .invoke("What is in the log?");
        return tools;
    }

    /** The facts from the first MCP calls go to the coordinator and to the log agent. */
    @Test
    void theFirstCallsFactsReachTheCoordinatorAndTheLogAgent() throws Exception {
        String facts = "Facts Java gathered before you started, from MCP servers:\n0. current time: 11:40\n";
        List<String> systemMessages = new ArrayList<>();
        Deque<AiMessage> replies = new ArrayDeque<>(List.of(
            AiMessage.from("{\"agentName\": \"logAgent\", \"arguments\": {\"logQuestion\": \"Any errors?\"}}"),
            AiMessage.from("Three errors."),
            AiMessage.from("{\"agentName\": \"done\", \"arguments\": {\"response\": \"Done.\"}}")
        ));
        ChatModel scripted = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                request.messages().stream().filter(SystemMessage.class::isInstance)
                    .map(message -> ((SystemMessage) message).text()).forEach(systemMessages::add);
                return ChatResponse.builder().aiMessage(replies.removeFirst()).build();
            }
        };
        SupportBot.coordinator(scripted, sampleLog(), sampleMetrics(), errorCodes(), SupportBot.Settings.DEFAULT, facts, new PrintStream(new ByteArrayOutputStream()))
            .invoke("Is it still failing?");
        assertTrue(systemMessages.getFirst().contains(facts), "coordinator: " + systemMessages.getFirst());
        assertEquals(SupportBot.logAgentInstructions(SupportBot.Settings.DEFAULT) + facts, systemMessages.get(1));
    }

    /** E3b: with the catalogue, searchLogs says what each code it found means. */
    @Test
    void searchLogsCanExplainTheErrorCodesItFinds() throws Exception {
        String found = new LogTools(SAMPLES.resolve("app.log"), errorCodes()).searchLogs("did not close|slow request");
        assertTrue(found.contains("Error codes in these lines: DB-2104, ORD-3002\nWhat they mean, from the catalogue:\nDB-2104 (WARN"), found);
        assertTrue(found.contains("\nORD-3002 ("), found);
    }

    /** E3c: findProblems returns the log's warnings and errors, their meanings and the main metrics. */
    @Test
    void findProblemsGathersTheLogTheCodesAndTheMetrics() throws Exception {
        String found = new ProblemFinder(
            new LogTools(SAMPLES.resolve("app.log"), errorCodes()), new MetricsTools(SAMPLES.resolve("metrics.csv"))
        ).findProblems();
        assertTrue(found.startsWith("Warnings and errors in the log:\n"), found);
        assertTrue(found.contains("\nORD-5031 (ERROR, orders-service): Connection pool exhausted"), found);
        assertTrue(found.contains("\nDB-2104 (WARN, database)"), found);
        assertTrue(found.endsWith("\ndb_connections_max: 14:00=10 14:02=10 14:04=10 14:06=10 14:08=10"), found);
        assertTrue(found.contains("\nrequest_latency_ms: 14:00=45"), found);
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

    /** Over a long log the newest lines matter most, so a search cut short keeps them and says how many it left out. */
    @Test
    void searchLogsKeepsTheNewestLinesWhenThereAreTooMany() {
        List<String> log = new ArrayList<>();
        for (int i = 1; i <= 25; i++) {
            log.add(String.format(Locale.ROOT, "2026-12-11 %02d:00:00 ERROR [ORD-5040] timeout %d", i % 24, i));
        }
        String found = new LogTools(log, null).searchLogs("ERROR");
        assertTrue(found.startsWith("(5 earlier lines not shown)\n2026-12-11 06:00:00 ERROR [ORD-5040] timeout 6\n"), found);
        assertTrue(found.endsWith("timeout 25\nError codes in these lines: ORD-5040"), found);
        assertEquals(22, found.lines().count(), found);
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

    private static List<String> sampleLog() throws Exception {
        return Files.readAllLines(SAMPLES.resolve("app.log"));
    }

    private static MetricsTools sampleMetrics() throws Exception {
        return new MetricsTools(SAMPLES.resolve("metrics.csv"));
    }

    private static AiMessage toolCall(String tool, String arguments) {
        return AiMessage.from(List.of(ToolExecutionRequest.builder().id("1").name(tool).arguments(arguments).build()));
    }
}
