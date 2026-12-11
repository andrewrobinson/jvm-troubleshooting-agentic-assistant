package com.javaassistant.assessment;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.javaassistant.ingest.ArtifactLoader;
import com.javaassistant.parse.GcLogArtifactParser;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class GcLogArtifactAssessorTest {

    private final ArtifactLoader loader = new ArtifactLoader();
    private final GcLogArtifactParser parser = new GcLogArtifactParser();
    private final GcLogArtifactAssessor engine = new GcLogArtifactAssessor();

    @Test
    void emitsFullGcAndHeapPressureFindings() throws Exception {
        var parsed = parser.parse(loader.load(Path.of("samples/g1_21_smallheap_fullgcs.log")));
        var evaluation = engine.evaluate(parsed);

        assertTrue(evaluation.findings().stream().anyMatch(finding -> finding.id().equals("gc-repeated-full-gcs")));
        assertTrue(evaluation.findings().stream().anyMatch(finding -> finding.id().equals("gc-heap-saturation")));
        assertTrue(evaluation.recommendedActions().stream().anyMatch(action -> action.id().equals("action-gc-repeated-full-gcs")));
    }
}
