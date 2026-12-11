package com.javaassistant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.javaassistant.ai.ConfiguredChatModel;
import com.javaassistant.diagnostics.AnalysisReport;
import com.javaassistant.ingest.ArtifactLoader;
import com.javaassistant.report.UserConsoleReportRenderer;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The whole analysis of the sample log, with a scripted model in place of the LLM. */
class GcLogAnalysisTest {

    private static final Path SAMPLE = Path.of("samples/g1_21_smallheap_fullgcs.log");
    private static final String ANSWER = """
        Summary:
        Heap saturation: the heap may be nearly full after every full GC.
        Key metrics:
        - fullGcCount: 19
        Likely issues:
        - Live data may fill the heap.
        Recommended actions:
        1. Capture a heap histogram.
        """;

    private final List<String> prompts = new ArrayList<>();
    private final List<String> toolResults = new ArrayList<>();

    @Test
    void showsTheLlmsAnswerAfterItsToolCall() throws Exception {
        AnalysisReport report = analyze(ANSWER);

        assertTrue(prompts.getFirst().contains("MODE: SINGLE_ARTIFACT"));
        assertTrue(prompts.getFirst().contains("GC_STARTING_SUMMARY"));
        assertEquals(1, toolResults.size());
        assertTrue(toolResults.getFirst().contains("GC pause percentile summary"), toolResults.getFirst());
        assertTrue(report.hasAiAgentBackedUserNarrative());

        String shown = new UserConsoleReportRenderer().render(report);
        assertTrue(shown.contains("Troubleshooting Assessment:\nHeap saturation"), shown);
        assertTrue(shown.contains("Recommended Actions:\n1. Capture a heap histogram."), shown);
    }

    @Test
    void holdsBackAnAnswerThatFailsAQualityGate() throws Exception {
        AnalysisReport report = analyze(ANSWER.replace("Capture a heap histogram.", "Switch to CMS."));

        assertFalse(report.hasAiAgentBackedUserNarrative());
        assertTrue(JVMTroubleshooter.heldBackReason(report).contains("CMS"), JVMTroubleshooter.heldBackReason(report));
    }

    @Test
    void reportsWhyTheModelCallFailed() throws Exception {
        AnalysisReport report = analyze(null);

        assertFalse(report.hasAiAgentBackedUserNarrative());
        assertTrue(JVMTroubleshooter.heldBackReason(report).contains("model is down"), JVMTroubleshooter.heldBackReason(report));
    }

    @Test
    void refusesAFileThatIsNotAGcLog(@TempDir Path folder) throws Exception {
        Path other = Files.writeString(folder.resolve("other.txt"), "hello");

        assertThrows(IOException.class, () -> new ArtifactLoader().load(other));
        assertEquals(1, JVMTroubleshooter.run(new String[] {"analyze", other.toString()}));
        assertEquals(2, JVMTroubleshooter.run(new String[] {"compare", "a", "b"}));
    }

    /** One computeGcView call, then the answer. A null answer makes the model fail. */
    private AnalysisReport analyze(String answer) throws IOException {
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                if (answer == null) {
                    throw new IllegalStateException("model is down");
                }
                if (request.messages().getLast() instanceof ToolExecutionResultMessage result) {
                    toolResults.add(result.text());
                    return reply(AiMessage.from(answer));
                }
                prompts.add(request.messages().getLast().toString());
                return reply(AiMessage.from(List.of(ToolExecutionRequest.builder()
                    .id("1").name("computeGcView").arguments("{\"arg0\":\"current\",\"arg1\":\"pause-percentiles\"}").build())));
            }
        };
        ConfiguredChatModel configured = new ConfiguredChatModel(model, "OLLAMA", "Ollama", "llama3.2", "llama3", 16384);
        return DiagnosticRuntimeFactory.diagnosticAgentOrchestrator(configured).analyze(new ArtifactLoader().load(SAMPLE));
    }

    private static ChatResponse reply(AiMessage message) {
        return ChatResponse.builder().aiMessage(message).build();
    }
}
