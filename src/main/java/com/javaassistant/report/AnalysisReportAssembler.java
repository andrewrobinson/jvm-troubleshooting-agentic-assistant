package com.javaassistant.report;

import com.javaassistant.diagnostics.ActionPriority;
import com.javaassistant.diagnostics.AnalysisReport;
import com.javaassistant.diagnostics.ConfidenceLevel;
import com.javaassistant.diagnostics.Finding;
import com.javaassistant.diagnostics.InputArtifact;
import com.javaassistant.diagnostics.ParsedArtifact;
import com.javaassistant.diagnostics.SeverityLevel;
import com.javaassistant.assessment.AssessmentResult;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Assembles a canonical analysis report from parsed artifacts and deterministic assessment output.
 */
public class AnalysisReportAssembler {

    public AnalysisReport assemble(
        InputArtifact inputArtifact,
        ParsedArtifact parsedArtifact,
        AssessmentResult assessmentResult
    ) {
        List<Finding> findings = assessmentResult.findings();
        SeverityLevel overallSeverity = findings.stream()
            .map(Finding::severity)
            .max(Comparator.comparingInt(this::severityRank))
            .orElse(SeverityLevel.LOW);
        ConfidenceLevel confidence = findings.stream()
            .map(Finding::confidence)
            .max(Comparator.comparingInt(this::confidenceRank))
            .orElse(ConfidenceLevel.LOW);

        String incidentSummary = summarize(findings, parsedArtifact, assessmentResult);
        String analysisId = generateAnalysisId(inputArtifact);

        return new AnalysisReport(
            AnalysisReport.CURRENT_SCHEMA_VERSION,
            analysisId,
            LocalDateTime.now(),
            incidentSummary,
            null,
            List.of(),
            overallSeverity,
            confidence,
            List.of(inputArtifact),
            List.of(parsedArtifact),
            parsedArtifact.evidence(),
            findings,
            assessmentResult.recommendedActions(),
            assessmentResult.missingData(),
            List.of("jcmd <pid> GC.class_histogram", "jcmd <pid> VM.native_memory summary")
        );
    }

    private String summarize(List<Finding> findings, ParsedArtifact parsedArtifact, AssessmentResult assessmentResult) {
        if (!findings.isEmpty()) {
            Finding topFinding = findings.stream()
                .max(Comparator.comparingInt(finding -> severityRank(finding.severity())))
                .orElseThrow();
            return String.format(
                Locale.ROOT,
                "%s analysis found %d issue(s); highest severity is %s and the top signal is \"%s\".",
                parsedArtifact.type().name(),
                findings.size(),
                topFinding.severity().name(),
                topFinding.title()
            );
        }

        if (!assessmentResult.missingData().isEmpty()) {
            return String.format(
                Locale.ROOT,
                "%s analysis completed with no confident findings, but additional data is needed.",
                parsedArtifact.type().name()
            );
        }

        return String.format(
            Locale.ROOT,
            "%s analysis completed with no deterministic issues detected.",
            parsedArtifact.type().name()
        );
    }

    private String generateAnalysisId(InputArtifact artifact) {
        String sourceName = artifact.metadata() != null && artifact.metadata().displayName() != null
            ? artifact.metadata().displayName().replaceAll("[^A-Za-z0-9._-]", "_")
            : "analysis";
        return DateTimeFormatter.ofPattern("yyyyMMddHHmmss").format(LocalDateTime.now()) + "-" + sourceName;
    }

    private int severityRank(SeverityLevel severityLevel) {
        return switch (severityLevel) {
            case LOW -> 1;
            case MEDIUM -> 2;
            case HIGH -> 3;
            case CRITICAL -> 4;
        };
    }

    private int confidenceRank(ConfidenceLevel confidenceLevel) {
        return switch (confidenceLevel) {
            case LOW -> 1;
            case MEDIUM -> 2;
            case HIGH -> 3;
        };
    }
}
