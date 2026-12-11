package com.javaassistant.orchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.javaassistant.agents.GCTools;
import com.javaassistant.context.DiagnosticContextIndexer;
import com.javaassistant.diagnostics.ArtifactMetadata;
import com.javaassistant.diagnostics.ArtifactType;
import com.javaassistant.diagnostics.Evidence;
import com.javaassistant.diagnostics.InputArtifact;
import com.javaassistant.diagnostics.ParsedArtifact;
import com.javaassistant.ingest.ArtifactLoader;
import com.javaassistant.parse.GcLogArtifactParser;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentToolRuntimeTest {

    private final ArtifactLoader loader = new ArtifactLoader();
    private final GcLogArtifactParser gcParser = new GcLogArtifactParser();
    private final DiagnosticContextIndexer indexer = new DiagnosticContextIndexer(
        DiagnosticContextIndexer.StartingContextBudget.forModel("OLLAMA", "qwen3:14b", "qwen3", 8192)
    );

    @TempDir
    Path tempDir;

    @Test
    void compactLocalToolBudgetsAreMoreConservativeThanDefaultBudgets() {
        assertEquals(new AgentToolRuntime.ToolBudget(12, 8, Integer.MAX_VALUE), AgentToolRuntime.ToolBudget.analyze());
        assertEquals(new AgentToolRuntime.ToolBudget(4, 2, 2), AgentToolRuntime.ToolBudget.analyzeCompactLocal());
    }

    @Test
    void recordsRetrievalAndFocusedComputationInvocations() throws Exception {
        var artifact = loader.load(Path.of("samples/g1_21_smallheap_fullgcs.log"));
        var indexedContext = indexer.index(artifact, gcParser.parse(artifact));
        AgentToolRuntime.Session session = AgentToolRuntime.createSession(
            "single-artifact-specialist-analysis",
            new AgentToolRuntime.ToolBudget(6, 4, Integer.MAX_VALUE),
            sessionContexts(indexedContext)
        );

        GCTools tools = new GCTools();
        String retrieval = AgentToolRuntime.withSession(session, () -> tools.fetchGcContext("", "gcId=45"));
        String computation = AgentToolRuntime.withSession(session, () -> tools.computeGcView("", "pause-percentiles"));

        assertTrue(retrieval.contains("Artifact:"));
        assertTrue(retrieval.contains("Slice: GC event 45"));
        assertTrue(retrieval.contains("Source:"));
        assertFalse(retrieval.contains("Artifact type:"));
        assertFalse(retrieval.contains("Kind:"));
        assertFalse(retrieval.contains("Traceability:"));
        assertTrue(computation.contains("GC pause percentile summary"));
        assertFalse(computation.contains("extractedData."));
        assertEquals(2, session.toolInvocations().size());
        assertEquals("fetchGcContext", session.toolInvocations().get(0).toolName());
        assertEquals("RETRIEVAL", session.toolInvocations().get(0).toolFamily());
        assertEquals(ArtifactType.GC_LOG, session.toolInvocations().get(0).artifactType());
        assertEquals("computeGcView", session.toolInvocations().get(1).toolName());
        assertEquals("COMPUTATION", session.toolInvocations().get(1).toolFamily());
    }

    @Test
    void enforcesAnalyzeRetrievalBudget() throws Exception {
        var artifact = loader.load(Path.of("samples/g1_21_smallheap_fullgcs.log"));
        var indexedContext = indexer.index(artifact, gcParser.parse(artifact));
        AgentToolRuntime.Session session = AgentToolRuntime.createSession(
            "single-artifact-specialist-analysis",
            new AgentToolRuntime.ToolBudget(6, 4, Integer.MAX_VALUE),
            sessionContexts(indexedContext)
        );

        GCTools tools = new GCTools();
        AgentToolRuntime.withSession(session, () -> tools.fetchGcContext("", "gcId=24"));
        AgentToolRuntime.withSession(session, () -> tools.fetchGcContext("", "gcId=45"));
        AgentToolRuntime.withSession(session, () -> tools.fetchGcContext("", "pattern=Evacuation Failure"));
        AgentToolRuntime.withSession(session, () -> tools.fetchGcContext("", "lines=640-650"));
        String fifthResponse = AgentToolRuntime.withSession(session, () -> tools.fetchGcContext("", "section=summary"));

        assertTrue(fifthResponse.contains("Tool budget exhausted"));
        assertEquals(5, session.toolInvocations().size());
        assertEquals("retrieval-budget-exhausted", session.toolInvocations().getLast().sliceId());
    }

    @Test
    void exposesRicherGcCauseAndFailureComputationViews() throws Exception {
        var artifact = loader.load(Path.of("samples/g1_21_smallheap_fullgcs.log"));
        var indexedContext = indexer.index(artifact, gcParser.parse(artifact));
        AgentToolRuntime.Session session = AgentToolRuntime.createSession(
            "single-artifact-specialist-analysis",
            AgentToolRuntime.ToolBudget.analyze(),
            sessionContexts(indexedContext)
        );

        GCTools tools = new GCTools();
        String causeDistribution = AgentToolRuntime.withSession(session, () -> tools.computeGcView("", "cause-distribution"));
        String recoverySummary = AgentToolRuntime.withSession(session, () -> tools.computeGcView("", "recovery-summary"));
        String g1CycleProgression = AgentToolRuntime.withSession(session, () -> tools.computeGcView("", "g1-cycle-progression"));
        String failureSummary = AgentToolRuntime.withSession(session, () -> tools.computeGcView("", "failure-summary"));

        assertTrue(causeDistribution.contains("Evacuation Failure"));
        assertTrue(causeDistribution.contains("G1 Compaction Pause"));
        assertTrue(causeDistribution.contains("dominantPauseCauseByTotalPauseMs"));
        assertTrue(causeDistribution.contains("causeTotalPauseMs"));
        assertTrue(recoverySummary.contains("GC recovery and headroom summary"));
        assertTrue(recoverySummary.contains("nearCapacityAfterGcCount"));
        assertTrue(recoverySummary.contains("averagePostGcOccupancyRatio"));
        assertTrue(g1CycleProgression.contains("G1 cycle-progression summary"));
        assertTrue(g1CycleProgression.contains("mixedPausesBeforeFirstFullGc"));
        assertTrue(g1CycleProgression.contains("lowReclaimHighRetentionFullGcCount"));
        assertTrue(failureSummary.contains("concurrentMarkAbortCount"));
        assertTrue(failureSummary.contains("fullCompactionAttemptCount"));
    }

    @Test
    void supportsTargetedGcCausePhaseAndGcIdTooling() throws Exception {
        var artifact = loader.load(Path.of("samples/g1_21_smallheap_fullgcs.log"));
        var indexedContext = indexer.index(artifact, gcParser.parse(artifact));
        AgentToolRuntime.Session session = AgentToolRuntime.createSession(
            "single-artifact-specialist-analysis",
            AgentToolRuntime.ToolBudget.analyze(),
            sessionContexts(indexedContext)
        );

        GCTools tools = new GCTools();
        String causeContext = AgentToolRuntime.withSession(session, () -> tools.fetchGcContext("", "cause=G1 Compaction Pause"));
        String phaseContext = AgentToolRuntime.withSession(session, () -> tools.fetchGcContext("", "phaseKind=CONCURRENT"));
        String causeView = AgentToolRuntime.withSession(session, () -> tools.computeGcView("", "cause=G1 Compaction Pause"));
        String gcIdView = AgentToolRuntime.withSession(session, () -> tools.computeGcView("", "gcId=45"));

        assertTrue(causeContext.contains("G1 Compaction Pause"));
        assertTrue(phaseContext.contains("Concurrent"));
        assertTrue(causeView.contains("requestedCause"));
        assertTrue(causeView.contains("matchingPauseCount"));
        assertTrue(gcIdView.contains("gcId"));
        assertTrue(gcIdView.contains("45"));
    }

    @Test
    void supportsGcTimeWindowAndStreakFocusedViews() throws Exception {
        var artifact = loader.load(Path.of("samples/g1_21_smallheap_fullgcs.log"));
        var indexedContext = indexer.index(artifact, gcParser.parse(artifact));
        AgentToolRuntime.Session session = AgentToolRuntime.createSession(
            "single-artifact-specialist-analysis",
            AgentToolRuntime.ToolBudget.analyze(),
            sessionContexts(indexedContext)
        );

        GCTools tools = new GCTools();
        String timeWindowView = AgentToolRuntime.withSession(session, () -> tools.computeGcView("", "start=6.6s,end=7.35s"));
        String streakView = AgentToolRuntime.withSession(session, () -> tools.computeGcView("", "streak=distress"));

        assertTrue(timeWindowView.contains("GC time-window summary"));
        assertTrue(timeWindowView.contains("resolvedStartElapsedSeconds"));
        assertTrue(timeWindowView.contains("resolvedEndElapsedSeconds"));
        assertTrue(timeWindowView.contains("fullGcCount"));
        assertTrue(streakView.contains("GC distress-cluster summary"));
        assertTrue(streakView.contains("distressEventCount"));
        assertTrue(streakView.contains("failureSignalCount"));
    }

    @Test
    void blankRetrievalProgressesAcrossTheSessionInsteadOfRepeatingTheFirstOmittedSlice() {
        var indexedContext = syntheticIndexedContext(320, 15);
        AgentToolRuntime.Session session = AgentToolRuntime.createSession(
            "single-artifact-specialist-analysis",
            AgentToolRuntime.ToolBudget.analyze(),
            sessionContexts(indexedContext)
        );

        GCTools tools = new GCTools();
        String first = AgentToolRuntime.withSession(session, () -> tools.fetchGcContext("", ""));
        String second = AgentToolRuntime.withSession(session, () -> tools.fetchGcContext("", ""));

        assertTrue(first.contains("[section13]"));
        assertTrue(second.contains("[section14]"));
    }

    private Map<String, com.javaassistant.context.IndexedArtifactDiagnosticContext> sessionContexts(
        com.javaassistant.context.IndexedArtifactDiagnosticContext indexedContext
    ) {
        LinkedHashMap<String, com.javaassistant.context.IndexedArtifactDiagnosticContext> contexts = new LinkedHashMap<>();
        contexts.put("current", indexedContext);
        contexts.put("primary", indexedContext);
        return contexts;
    }

    private com.javaassistant.context.IndexedArtifactDiagnosticContext syntheticIndexedContext(int lineCount, int sectionCount) {
        StringBuilder builder = new StringBuilder();
        for (int lineNumber = 1; lineNumber <= lineCount; lineNumber++) {
            builder.append("synthetic-line-").append(lineNumber);
            if (lineNumber == lineCount) {
                builder.append(" late-clue");
            }
            if (lineNumber < lineCount) {
                builder.append('\n');
            }
        }
        InputArtifact artifact = new InputArtifact(
            ArtifactType.GC_LOG,
            new ArtifactMetadata(
                "/tmp/synthetic-gc.log",
                "synthetic-gc.log",
                builder.length(),
                LocalDateTime.of(2026, 4, 1, 12, 0),
                Map.of()
            ),
            builder.toString()
        );
        LinkedHashMap<String, Object> extractedData = new LinkedHashMap<>();
        for (int index = 1; index <= sectionCount; index++) {
            extractedData.put("section" + index, Map.of("value", "v".repeat(180)));
        }
        ParsedArtifact parsedArtifact = new ParsedArtifact(
            ArtifactType.GC_LOG,
            artifact.metadata(),
            "synthetic-parser",
            extractedData,
            List.of(new Evidence(
                "late-clue",
                artifact.metadata().sourcePath(),
                "Late clue",
                "A late clue is present near the file tail.",
                "synthetic-line-320 late-clue",
                List.of(320),
                Map.of("lineNumber", 320)
            )),
            List.of()
        );
        return indexer.index(artifact, parsedArtifact);
    }
}
