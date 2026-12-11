package com.javaassistant;

import com.javaassistant.ai.ConfiguredChatModel;
import com.javaassistant.assessment.GcLogArtifactAssessor;
import com.javaassistant.ingest.ArtifactLoader;
import com.javaassistant.orchestration.DiagnosticAgentOrchestrator;
import com.javaassistant.parse.GcLogArtifactParser;
import com.javaassistant.report.AnalysisReportAssembler;

/**
 * Builds the analysis pipeline, for the command line and for tests.
 */
public final class DiagnosticRuntimeFactory {

    private DiagnosticRuntimeFactory() {
    }

    public static ArtifactLoader artifactLoader() {
        return new ArtifactLoader();
    }

    public static DiagnosticAgentOrchestrator diagnosticAgentOrchestrator(ConfiguredChatModel configuredChatModel) {
        return new DiagnosticAgentOrchestrator(
            new GcLogArtifactParser(),
            new GcLogArtifactAssessor(),
            new AnalysisReportAssembler(),
            configuredChatModel
        );
    }
}
