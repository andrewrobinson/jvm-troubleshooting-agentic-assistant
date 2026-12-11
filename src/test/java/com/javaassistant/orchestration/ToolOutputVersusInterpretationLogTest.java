package com.javaassistant.orchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.javaassistant.ai.LoggingChatModel;
import com.javaassistant.ingest.ArtifactLoader;
import com.javaassistant.testsupport.LegacyGcToolCallingStubChatModel;
import com.javaassistant.testsupport.OrchestratorTestSupport;
import com.javaassistant.testsupport.RoutingStubChatModel;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Checks that the model log separates what Java produced from what the LLM wrote. */
class ToolOutputVersusInterpretationLogTest {

    private static final String ONLY_TOOL_CALLS = "Before its interpretation, the LLM returned nothing but tool calls";
    private static final String ONLY_REQUESTED = "Java ran only tools the LLM had asked for";
    private static final String EXACT_RESULTS = "Every tool result the LLM received is exactly what Java produced";
    private static final String NO_EARLIER_TEXT = "The prompt quotes no earlier LLM interpretation";

    private final ArtifactLoader loader = new ArtifactLoader();

    @TempDir
    Path tempDir;

    @AfterEach
    void clearListener() {
        AgentToolRuntime.setToolOutputListener(null);
    }

    @Test
    void analyzeRunsToolsInJavaBeforeTheOnlyInterpretation() throws Exception {
        Path file = tempDir.resolve("model.log");
        try (LoggingChatModel model = logging(new LegacyGcToolCallingStubChatModel(), file)) {
            OrchestratorTestSupport.createOrchestrator(model).analyze(loader.load(
                Path.of("src/test/resources/reference-incidents/analyze-gc-legacy-g1-pressure/gc_legacy_g1_pressure_large.log")
            ));
        }

        String log = Files.readString(file);
        assertInOrder(log,
            "RECEIVED FROM LLM  exchange 1 | LLM ASKED FOR TOOLS |",
            "JAVA TOOL OUTPUT  fetchGcContext",
            "JAVA TOOL OUTPUT  computeGcView",
            "TOOL RESULT from fetchGcContext: exactly the JAVA TOOL OUTPUT logged above",
            "TOOL RESULT from computeGcView: exactly the JAVA TOOL OUTPUT logged above",
            "RECEIVED FROM LLM  exchange 2 | LLM INTERPRETATION |",
            "WHO DID WHAT  up to exchange 2",
            "1. JAVA  wrote the prompt",
            "2. LLM   asked for fetchGcContext",
            "3. LLM   asked for computeGcView",
            "4. JAVA  ran fetchGcContext",
            "5. JAVA  ran computeGcView",
            "6. LLM   wrote its interpretation",
            "YES  " + ONLY_TOOL_CALLS,
            "YES  " + ONLY_REQUESTED,
            "YES  " + EXACT_RESULTS,
            "YES  " + NO_EARLIER_TEXT
        );
    }

    @Test
    void correlateShowsThatTheLastPromptQuotesEarlierInterpretations() throws Exception {
        Path file = tempDir.resolve("model.log");
        try (LoggingChatModel model = logging(new RoutingStubChatModel(), file)) {
            OrchestratorTestSupport.createOrchestrator(model).correlate(List.of(
                loader.load(Path.of("samples/container_memory_pressure_snapshot.txt")),
                loader.load(Path.of("samples/kernel_oom_kill.log")),
                loader.load(Path.of("samples/pod_oomkilled_describe.txt"))
            ));
        }

        List<String> checks = Files.readString(file).lines().filter(line -> line.contains(NO_EARLIER_TEXT)).toList();
        assertEquals(4, checks.size(), checks.toString());
        assertTrue(checks.subList(0, 3).stream().allMatch(line -> line.startsWith("  YES")), checks.toString());
        assertTrue(checks.getLast().startsWith("  NO"), checks.toString());
    }

    @Test
    void saysNoWhenTheLlmWritesTextAlongsideAToolCall() throws Exception {
        String log = runByHand(AiMessage.from("I already suspect a leak.", List.of(call())), "real output");

        assertTrue(log.contains("LLM ASKED FOR TOOLS AND WROTE TEXT"), log);
        assertTrue(log.contains("NO   " + ONLY_TOOL_CALLS + " (it also wrote text in exchange 1)"), log);
        assertTrue(log.contains("YES  " + EXACT_RESULTS), log);
    }

    @Test
    void saysNoWhenAToolResultIsNotWhatJavaProduced() throws Exception {
        String log = runByHand(AiMessage.from(List.of(call())), "changed output");

        assertTrue(log.contains("NO   " + EXACT_RESULTS + " (computeGcView)"), log);
        assertTrue(log.contains("YES  " + ONLY_TOOL_CALLS), log);
    }

    @Test
    void saysNoWhenJavaRunsAToolTheLlmDidNotAskFor() throws Exception {
        Path file = tempDir.resolve("model.log");
        try (LoggingChatModel model = logging(replies(AiMessage.from("Summary: done")), file)) {
            model.toolRan("computeGcView", "", "summary", "earlier output");
            model.chat(ChatRequest.builder().messages(UserMessage.from("Analyze.")).build());
        }
        assertTrue(Files.readString(file).contains("NOT asked for by the LLM"));

        Path second = tempDir.resolve("second.log");
        try (LoggingChatModel model = logging(replies(AiMessage.from(List.of(call())), AiMessage.from("Summary: done")), second)) {
            model.chat(ChatRequest.builder().messages(UserMessage.from("Analyze.")).build());
            model.toolRan("computeGcView", "", "summary", "real output");
            model.toolRan("fetchGcContext", "", "", "extra output");
            model.chat(followUp(AiMessage.from(List.of(call())), "real output"));
        }
        String log = Files.readString(second);
        assertTrue(log.contains("NO   " + ONLY_REQUESTED + " (fetchGcContext)"), log);
    }

    /** One tool call, then an interpretation, with the tool result sent back given by the test. */
    private String runByHand(AiMessage firstReply, String resultSentBack) throws Exception {
        Path file = tempDir.resolve("model.log");
        try (LoggingChatModel model = logging(replies(firstReply, AiMessage.from("Summary: done")), file)) {
            model.chat(ChatRequest.builder().messages(UserMessage.from("Analyze.")).build());
            model.toolRan("computeGcView", "", "summary", "real output");
            model.chat(followUp(firstReply, resultSentBack));
        }
        return Files.readString(file);
    }

    private static ChatRequest followUp(AiMessage firstReply, String result) {
        return ChatRequest.builder()
            .messages(UserMessage.from("Analyze."), firstReply, ToolExecutionResultMessage.from("call-1", "computeGcView", result))
            .build();
    }

    private static ToolExecutionRequest call() {
        return ToolExecutionRequest.builder().id("call-1").name("computeGcView").arguments("{\"arg1\":\"summary\"}").build();
    }

    private static ChatModel replies(AiMessage... replies) {
        Deque<AiMessage> remaining = new ArrayDeque<>(List.of(replies));
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                return ChatResponse.builder().aiMessage(remaining.removeFirst()).build();
            }
        };
    }

    private static LoggingChatModel logging(ChatModel delegate, Path file) throws Exception {
        LoggingChatModel model = LoggingChatModel.wrap(delegate, file, "Test", "fake-model");
        AgentToolRuntime.setToolOutputListener(model::toolRan);
        return model;
    }

    private static void assertInOrder(String log, String... parts) {
        int from = 0;
        for (String part : parts) {
            int at = log.indexOf(part, from);
            assertTrue(at >= 0, "Missing, or out of order: " + part + "\n" + log);
            from = at + part.length();
        }
    }
}
