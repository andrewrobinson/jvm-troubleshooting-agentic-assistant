package com.javaassistant.orchestration;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.javaassistant.context.ContextCoverage;
import com.javaassistant.diagnostics.AgentQualityGateStatus;
import com.javaassistant.diagnostics.AgentToolInvocation;
import com.javaassistant.diagnostics.ArtifactType;
import com.javaassistant.diagnostics.ModelExecutionTraceability;
import java.util.List;
import org.junit.jupiter.api.Test;

class AgentQualityGateEvaluatorTest {

    private final AgentQualityGateEvaluator evaluator = new AgentQualityGateEvaluator();
    private static final ModelExecutionTraceability TEST_MODEL_EXECUTION = new ModelExecutionTraceability(
        "TEST",
        "Test Chat Model",
        "fake-model",
        "fake-model",
        "GCLogAgent.analyze",
        "v1"
    );

    @Test
    void passesWhenCoverageIsIncompleteButNarrativeClearlyStatesUncertainty() {
        List<?> gates = evaluator.evaluate(
            "Summary: Heap saturation may be the issue, but more data may still help.",
            List.of("Heap saturation"),
            List.of("gc-heap-occupancy-peak"),
            List.of(),
            List.of(new ContextCoverage("/tmp/gc.log", List.of("summary"), List.of("raw-tail"), List.of(), List.of(), true)),
            List.of(),
            TEST_MODEL_EXECUTION,
            null
        );

        assertTrue(gates.stream().anyMatch(item ->
            item instanceof com.javaassistant.diagnostics.AgentQualityGateResult result
                && result.gateId().equals("coverage-aware-confidence")
                && result.status() == AgentQualityGateStatus.PASSED
        ));
    }

    @Test
    void warnsWhenCoverageIsIncompleteAndNoRetrievalOccurredWithoutClearUncertainty() {
        List<?> gates = evaluator.evaluate(
            "Summary: Heap saturation remains the main issue in this GC log.",
            List.of("Heap saturation"),
            List.of("gc-heap-occupancy-peak"),
            List.of(),
            List.of(new ContextCoverage("/tmp/gc.log", List.of("summary"), List.of("raw-tail"), List.of(), List.of(), true)),
            List.of(),
            TEST_MODEL_EXECUTION,
            null
        );

        assertTrue(gates.stream().anyMatch(item ->
            item instanceof com.javaassistant.diagnostics.AgentQualityGateResult result
                && result.gateId().equals("coverage-aware-confidence")
                && result.status() == AgentQualityGateStatus.WARNING
        ));
    }

    @Test
    void failsWhenCoverageIsIncompleteAndNarrativeStaysHighlyCertainWithoutRetrieval() {
        List<?> gates = evaluator.evaluate(
            "Summary: This clearly proves the root cause is heap saturation.",
            List.of("Heap saturation"),
            List.of("gc-heap-occupancy-peak"),
            List.of(),
            List.of(new ContextCoverage("/tmp/gc.log", List.of("summary"), List.of("raw-tail"), List.of(), List.of(), true)),
            List.of(),
            TEST_MODEL_EXECUTION,
            null
        );

        assertTrue(gates.stream().anyMatch(item ->
            item instanceof com.javaassistant.diagnostics.AgentQualityGateResult result
                && result.gateId().equals("coverage-aware-confidence")
                && result.status() == AgentQualityGateStatus.FAILED
        ));
    }

    @Test
    void passesCoverageAwareConfidenceGateAfterRetrievalWhenCoverageLooksResolved() {
        List<?> gates = evaluator.evaluate(
            "Summary: Heap saturation remains the most likely issue after reviewing additional GC context.",
            List.of("Heap saturation"),
            List.of("gc-heap-occupancy-peak"),
            List.of(),
            List.of(new ContextCoverage("/tmp/gc.log", List.of("summary"), List.of("raw-tail"), List.of(), List.of(), true)),
            List.of(new AgentToolInvocation(
                "fetchGcContext",
                "RETRIEVAL",
                ArtifactType.GC_LOG,
                "/tmp/gc.log",
                "gcId=45",
                "raw-search-gc-45",
                "GC event 45",
                "/tmp/gc.log lines 640-648",
                false,
                false
            )),
            TEST_MODEL_EXECUTION,
            null
        );

        assertTrue(gates.stream().anyMatch(item ->
            item instanceof com.javaassistant.diagnostics.AgentQualityGateResult result
                && result.gateId().equals("coverage-aware-confidence")
                && result.status() == AgentQualityGateStatus.PASSED
        ));
    }

    @Test
    void passesCoverageAwareConfidenceGateAfterComputationWhenCoverageLooksResolved() {
        List<?> gates = evaluator.evaluate(
            "Summary: The checkout hotspot remains the clearest regression lead after comparing focused execution summaries.",
            List.of("checkout hotspot"),
            List.of("jfr-execution-hotspot"),
            List.of(),
            List.of(new ContextCoverage("/tmp/current.jfr", List.of("executionHotspotSummary"), List.of(), List.of(), List.of(), true)),
            List.of(new AgentToolInvocation(
                "computeJfrView",
                "COMPUTATION",
                ArtifactType.GC_LOG,
                "/tmp/current.jfr",
                "execution-hotspots",
                "jfr-execution-hotspots",
                "JFR execution hotspot computation view",
                "extractedData.executionHotspotSummary",
                false,
                false
            )),
            TEST_MODEL_EXECUTION,
            null
        );

        assertTrue(gates.stream().anyMatch(item ->
            item instanceof com.javaassistant.diagnostics.AgentQualityGateResult result
                && result.gateId().equals("coverage-aware-confidence")
                && result.status() == AgentQualityGateStatus.PASSED
        ));
    }

    @Test
    void failsHighlyCertainNarrativeWhenRetrievedContextStillReportsMoreAvailable() {
        List<?> gates = evaluator.evaluate(
            "Summary: This clearly proves the root cause is heap saturation.",
            List.of("Heap saturation"),
            List.of("gc-heap-occupancy-peak"),
            List.of(),
            List.of(new ContextCoverage("/tmp/gc.log", List.of("summary"), List.of("raw-tail"), List.of(), List.of(), true)),
            List.of(new AgentToolInvocation(
                "fetchGcContext",
                "RETRIEVAL",
                ArtifactType.GC_LOG,
                "/tmp/gc.log",
                "",
                "raw-chunk-013",
                "Raw file chunk 13",
                "/tmp/gc.log lines 289-312",
                false,
                true
            )),
            TEST_MODEL_EXECUTION,
            null
        );

        assertTrue(gates.stream().anyMatch(item ->
            item instanceof com.javaassistant.diagnostics.AgentQualityGateResult result
                && result.gateId().equals("coverage-aware-confidence")
                && result.status() == AgentQualityGateStatus.FAILED
        ));
    }

    @Test
    void passesWhenRetrievedContextStillHasMoreAvailableButNarrativeStatesUncertainty() {
        List<?> gates = evaluator.evaluate(
            "Summary: Heap saturation is likely, but more GC context may still change the picture.",
            List.of("Heap saturation"),
            List.of("gc-heap-occupancy-peak"),
            List.of(),
            List.of(new ContextCoverage("/tmp/gc.log", List.of("summary"), List.of("raw-tail"), List.of(), List.of(), true)),
            List.of(new AgentToolInvocation(
                "fetchGcContext",
                "RETRIEVAL",
                ArtifactType.GC_LOG,
                "/tmp/gc.log",
                "",
                "raw-chunk-013",
                "Raw file chunk 13",
                "/tmp/gc.log lines 289-312",
                false,
                true
            )),
            TEST_MODEL_EXECUTION,
            null
        );

        assertTrue(gates.stream().anyMatch(item ->
            item instanceof com.javaassistant.diagnostics.AgentQualityGateResult result
                && result.gateId().equals("coverage-aware-confidence")
                && result.status() == AgentQualityGateStatus.PASSED
        ));
    }

    @Test
    void passesWhenALaterRetrievalResolvesAnEarlierIncompleteOne() {
        List<?> gates = evaluator.evaluate(
            "Summary: Heap saturation remains the most likely issue after reviewing the additional GC context.",
            List.of("Heap saturation"),
            List.of("gc-heap-occupancy-peak"),
            List.of(),
            List.of(new ContextCoverage("/tmp/gc.log", List.of("summary"), List.of("raw-tail"), List.of(), List.of(), true)),
            List.of(
                new AgentToolInvocation(
                    "fetchGcContext",
                    "RETRIEVAL",
                    ArtifactType.GC_LOG,
                    "/tmp/gc.log",
                    "",
                    "raw-chunk-013",
                    "Raw file chunk 13",
                    "/tmp/gc.log lines 289-312",
                    false,
                    true
                ),
                new AgentToolInvocation(
                    "fetchGcContext",
                    "RETRIEVAL",
                    ArtifactType.GC_LOG,
                    "/tmp/gc.log",
                    "gcId=45",
                    "raw-search-gc-45",
                    "GC event 45",
                    "/tmp/gc.log lines 640-648",
                    false,
                    false
                )
            ),
            TEST_MODEL_EXECUTION,
            null
        );

        assertTrue(gates.stream().anyMatch(item ->
            item instanceof com.javaassistant.diagnostics.AgentQualityGateResult result
                && result.gateId().equals("coverage-aware-confidence")
                && result.status() == AgentQualityGateStatus.PASSED
        ));
    }

    @Test
    void failsWhenCoverageWasIncompleteForOneArtifactButOnlyAnotherArtifactWasRetrieved() {
        List<?> gates = evaluator.evaluate(
            "Summary: This clearly proves the current heap histogram is the root cause.",
            List.of("Heap growth"),
            List.of("histogram-growth"),
            List.of(),
            List.of(
                new ContextCoverage("/tmp/baseline.histo", List.of("summary"), List.of(), List.of(), List.of(), true),
                new ContextCoverage("/tmp/current.histo", List.of("summary"), List.of(), List.of(), List.of(), true)
            ),
            List.of(new AgentToolInvocation(
                "fetchHistogramContext",
                "RETRIEVAL",
                ArtifactType.GC_LOG,
                "/tmp/current.histo",
                "",
                "section13",
                "Additional structured context: Section13",
                "extractedData.section13",
                false,
                false
            )),
            TEST_MODEL_EXECUTION,
            null
        );

        assertTrue(gates.stream().anyMatch(item ->
            item instanceof com.javaassistant.diagnostics.AgentQualityGateResult result
                && result.gateId().equals("coverage-aware-confidence")
                && result.status() == AgentQualityGateStatus.FAILED
        ));
    }

    @Test
    void failsWhenModelExecutionTraceabilityIsMissing() {
        List<?> gates = evaluator.evaluate(
            "Summary: Heap pressure remains elevated.",
            List.of("Heap pressure"),
            List.of("gc-heap-occupancy-peak"),
            List.of(),
            List.of(),
            List.of(),
            null,
            null
        );

        assertTrue(gates.stream().anyMatch(item ->
            item instanceof com.javaassistant.diagnostics.AgentQualityGateResult result
                && result.gateId().equals("model-execution-traceability")
                && result.status() == AgentQualityGateStatus.FAILED
        ));
    }

    @Test
    void includesInvocationFailureDetailWhenTheModelCallThrowsBeforeResponding() {
        List<?> gates = evaluator.evaluate(
            null,
            List.of("Deadlock"),
            List.of("thread-dump-deadlock"),
            List.of(),
            List.of(),
            List.of(),
            TEST_MODEL_EXECUTION,
            "OCI 401 unauthorized"
        );

        assertTrue(gates.stream().anyMatch(item ->
            item instanceof com.javaassistant.diagnostics.AgentQualityGateResult result
                && result.gateId().equals("response-not-empty")
                && result.status() == AgentQualityGateStatus.FAILED
                && result.detail().contains("OCI 401 unauthorized")
        ));
    }

    @Test
    void failsWhenRequiredTroubleshootingSectionsAreMissing() {
        List<?> gates = evaluator.evaluate(
            """
                Summary:
                Heap pressure remains elevated.
                Likely issues:
                - Full GC activity suggests the heap is saturated.
                """,
            List.of("Heap pressure"),
            List.of("gc-heap-occupancy-peak"),
            List.of(),
            List.of(),
            List.of(),
            TEST_MODEL_EXECUTION,
            null
        );

        assertTrue(gates.stream().anyMatch(item ->
            item instanceof com.javaassistant.diagnostics.AgentQualityGateResult result
                && result.gateId().equals("troubleshooting-response-structure")
                && result.status() == AgentQualityGateStatus.FAILED
                && result.detail().contains("Key metrics:")
                && result.detail().contains("Recommended actions:")
        ));
    }

    @Test
    void passesWhenRequiredTroubleshootingSectionsArePresent() {
        List<?> gates = evaluator.evaluate(
            structuredNarrative(),
            List.of("Heap pressure"),
            List.of("gc-heap-occupancy-peak"),
            List.of(),
            List.of(),
            List.of(),
            TEST_MODEL_EXECUTION,
            null
        );

        assertTrue(gates.stream().anyMatch(item ->
            item instanceof com.javaassistant.diagnostics.AgentQualityGateResult result
                && result.gateId().equals("troubleshooting-response-structure")
                && result.status() == AgentQualityGateStatus.PASSED
        ));
    }

    @Test
    void acceptsEmphasizedSectionHeadingsWhenTheyRemainParseable() {
        List<?> gates = evaluator.evaluate(
            """
                **Summary:** Heap pressure remains elevated.
                **Key metrics:**
                - fullGcCount: 3
                - maxPauseMs: 681.585
                **Likely issues:**
                - Repeated full GCs indicate the heap is close to saturation.
                **Recommended actions:**
                1. Capture a heap histogram.
                2. Review allocation spikes.
                """,
            List.of("Heap pressure"),
            List.of("gc-heap-occupancy-peak"),
            List.of(),
            List.of(),
            List.of(),
            TEST_MODEL_EXECUTION,
            null
        );

        assertTrue(gates.stream().anyMatch(item ->
            item instanceof com.javaassistant.diagnostics.AgentQualityGateResult result
                && result.gateId().equals("troubleshooting-response-structure")
                && result.status() == AgentQualityGateStatus.PASSED
        ));
    }

    private String structuredNarrative() {
        return """
            Summary:
            Heap pressure remains elevated after GC.
            Key metrics:
            - fullGcCount: 3
            - maxPauseMs: 681.585
            Likely issues:
            - Repeated full GCs indicate the heap is saturated.
            Recommended actions:
            1. Capture a heap histogram.
            2. Review recent allocation spikes.
            """;
    }

    private static final String SECTIONS_BEFORE_ACTIONS = """
        Summary: The heap stays nearly full after every full GC.
        Key metrics: 19 full GCs; peak post-GC occupancy 99.9%.
        Likely issues: Live data fills the heap.
        """;

    private com.javaassistant.diagnostics.AgentQualityGateResult gate(String gateId, String recommendedActions) {
        List<com.javaassistant.diagnostics.AgentQualityGateResult> gates = evaluator.evaluate(
            SECTIONS_BEFORE_ACTIONS + "Recommended actions:\n" + recommendedActions,
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            TEST_MODEL_EXECUTION,
            null
        );
        return gates.stream().filter(result -> result.gateId().equals(gateId)).findFirst().orElseThrow();
    }

    @Test
    void failsWhenARecommendedActionSuggestsAForbiddenFlag() {
        var result = gate(
            "no-forbidden-flags",
            "1. Review class-loader churn.\n5. Consider using the -XX:+ExplicitGCInvokesConcurrentAndUnloadsClasses option.\n"
        );

        assertTrue(result.status() == AgentQualityGateStatus.FAILED, result.toString());
        assertTrue(result.detail().contains("-XX:+ExplicitGCInvokesConcurrentAndUnloadsClasses"), result.detail());
        assertTrue(!evaluator.passesBlockingGates(List.of(result)));
    }

    @Test
    void catchesAForbiddenFlagWrittenWithoutItsPrefix() {
        var result = gate("no-forbidden-flags", "1. Enable TraceClassLoading to see which classes load.\n");

        assertTrue(result.status() == AgentQualityGateStatus.FAILED, result.toString());
        assertTrue(result.detail().contains("-XX:+TraceClassLoading"), result.detail());
    }

    @Test
    void passesWhenAForbiddenFlagIsOnlyWarnedAgainst() {
        var result = gate("no-forbidden-flags", "1. Increase -Xmx.\n2. Avoid -XX:+ExplicitGCInvokesConcurrentAndUnloadsClasses as a generic fix.\n");

        assertTrue(result.status() == AgentQualityGateStatus.PASSED, result.toString());
    }

    @Test
    void passesWhenNoForbiddenFlagIsSuggested() {
        var result = gate("no-forbidden-flags", "1. Take a class histogram with jcmd GC.class_histogram.\n2. Raise -Xmx if the live data is legitimate.\n");

        assertTrue(result.status() == AgentQualityGateStatus.PASSED, result.toString());
    }

    @Test
    void failsWhenARecommendedActionSuggestsSwitchingToCms() {
        var result = gate(
            "no-removed-collectors",
            "6. Consider alternative collectors: if the issue persists, consider switching to a different garbage collector, such as ZGC or CMS.\n"
        );

        assertTrue(result.status() == AgentQualityGateStatus.FAILED, result.toString());
        assertTrue(result.detail().contains("removed in JDK 14"), result.detail());
    }

    @Test
    void failsWhenARecommendedActionEnablesCmsByFlag() {
        var result = gate("no-removed-collectors", "1. Run with -XX:+UseConcMarkSweepGC.\n");

        assertTrue(result.status() == AgentQualityGateStatus.FAILED, result.toString());
    }

    @Test
    void passesWhenARecommendedActionMovesAwayFromCms() {
        var result = gate("no-removed-collectors", "1. Switch from CMS to G1, since CMS was removed in JDK 14.\n");

        assertTrue(result.status() == AgentQualityGateStatus.PASSED, result.toString());
    }
}
