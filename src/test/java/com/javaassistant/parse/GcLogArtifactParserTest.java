package com.javaassistant.parse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.javaassistant.ingest.ArtifactLoader;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GcLogArtifactParserTest {

    private final ArtifactLoader loader = new ArtifactLoader();
    private final GcLogArtifactParser parser = new GcLogArtifactParser();

    @Test
    void parsesG1GcLogSummary() throws Exception {
        var parsed = parser.parse(loader.load(Path.of("samples/g1_21_smallheap_fullgcs.log")));

        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) parsed.extractedData().get("summary");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> pauses = (List<Map<String, Object>>) parsed.extractedData().get("pauses");
        @SuppressWarnings("unchecked")
        Map<String, Object> failureSummary = (Map<String, Object>) parsed.extractedData().get("failureSummary");
        @SuppressWarnings("unchecked")
        Map<String, Object> phaseSummary = (Map<String, Object>) parsed.extractedData().get("phaseSummary");
        @SuppressWarnings("unchecked")
        Map<String, Object> cpuSummary = (Map<String, Object>) parsed.extractedData().get("cpuSummary");

        assertEquals("G1", parsed.extractedData().get("collector"));
        assertTrue(((Number) summary.get("eventCount")).longValue() > 0);
        assertTrue(((Number) summary.get("maxPauseMs")).doubleValue() > 0.0);
        assertTrue(((Number) summary.get("fullGcCount")).longValue() >= 3L);
        assertTrue(((Number) pauses.getFirst().get("lineNumber")).longValue() > 0L);
        assertTrue(String.valueOf(pauses.getFirst().get("absoluteTimestamp")).startsWith("2024-04-16T08:32"));
        assertTrue(pauses.stream().anyMatch(pause -> "Evacuation Failure".equals(String.valueOf(pause.get("cause")))));
        assertTrue(((Number) failureSummary.get("evacuationFailurePauseCount")).longValue() > 0L);
        assertTrue(((Number) failureSummary.get("concurrentMarkAbortCount")).longValue() > 0L);
        assertTrue(((Number) failureSummary.get("fullCompactionAttemptCount")).longValue() > 0L);
        assertTrue(((Number) phaseSummary.get("phaseSampleCount")).longValue() > 0L);
        assertTrue(((Number) cpuSummary.get("maxRealSeconds")).doubleValue() > 0.0d);
        assertTrue(parsed.evidence().stream().anyMatch(evidence -> evidence.id().equals("gc-full-gc-summary")));
        assertTrue(parsed.evidence().stream().anyMatch(evidence -> evidence.id().equals("gc-heap-occupancy-peak")));
        assertTrue(parsed.warnings().isEmpty());
    }
}
