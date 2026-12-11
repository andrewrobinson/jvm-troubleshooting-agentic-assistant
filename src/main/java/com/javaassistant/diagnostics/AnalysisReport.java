package com.javaassistant.diagnostics;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Canonical report contract that the console and JSON renderers show.
 */
public record AnalysisReport(
    int schemaVersion,
    String analysisId,
    LocalDateTime createdAt,
    String incidentSummary,
    String userNarrative,
    List<AgentTraceability> agentTraceability,
    SeverityLevel overallSeverity,
    ConfidenceLevel confidence,
    List<InputArtifact> inputArtifacts,
    List<ParsedArtifact> parsedArtifacts,
    List<Evidence> evidence,
    List<Finding> findings,
    List<RecommendedAction> recommendedActions,
    List<String> missingData,
    List<String> followUpCommands
) {

    public static final int CURRENT_SCHEMA_VERSION = 1;

    public AnalysisReport {
        agentTraceability = agentTraceability == null
            ? List.of()
            : Collections.unmodifiableList(new ArrayList<>(agentTraceability));
        inputArtifacts = inputArtifacts == null
            ? List.of()
            : Collections.unmodifiableList(new ArrayList<>(inputArtifacts));
        parsedArtifacts = parsedArtifacts == null
            ? List.of()
            : Collections.unmodifiableList(new ArrayList<>(parsedArtifacts));
        evidence = evidence == null
            ? List.of()
            : Collections.unmodifiableList(new ArrayList<>(evidence));
        findings = findings == null
            ? List.of()
            : Collections.unmodifiableList(new ArrayList<>(findings));
        recommendedActions = recommendedActions == null
            ? List.of()
            : Collections.unmodifiableList(new ArrayList<>(recommendedActions));
        missingData = missingData == null
            ? List.of()
            : Collections.unmodifiableList(new ArrayList<>(missingData));
        followUpCommands = followUpCommands == null
            ? List.of()
            : Collections.unmodifiableList(new ArrayList<>(followUpCommands));
    }

    public Map<String, Object> toCanonicalMap() {
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("schemaVersion", schemaVersion);
        canonical.put("analysisId", analysisId);
        canonical.put("createdAt", createdAt != null ? createdAt.toString() : null);
        canonical.put("incidentSummary", incidentSummary);
        canonical.put("userNarrative", userNarrative);
        canonical.put("agentTraceability", agentTraceability.stream().map(AgentTraceability::toCanonicalMap).toList());
        canonical.put("overallSeverity", overallSeverity != null ? overallSeverity.name() : null);
        canonical.put("confidence", confidence != null ? confidence.name() : null);
        canonical.put("inputArtifacts", inputArtifacts.stream().map(InputArtifact::toCanonicalMap).toList());
        canonical.put("parsedArtifacts", parsedArtifacts.stream().map(ParsedArtifact::toCanonicalMap).toList());
        canonical.put("evidence", evidence.stream().map(Evidence::toCanonicalMap).toList());
        canonical.put("findings", findings.stream().map(Finding::toCanonicalMap).toList());
        canonical.put("recommendedActions", recommendedActions.stream().map(RecommendedAction::toCanonicalMap).toList());
        canonical.put("missingData", missingData);
        canonical.put("followUpCommands", followUpCommands);
        return canonical;
    }

    public AnalysisReport withIncidentSummary(String updatedIncidentSummary) {
        return new AnalysisReport(
            schemaVersion,
            analysisId,
            createdAt,
            updatedIncidentSummary,
            userNarrative,
            agentTraceability,
            overallSeverity,
            confidence,
            inputArtifacts,
            parsedArtifacts,
            evidence,
            findings,
            recommendedActions,
            missingData,
            followUpCommands
        );
    }

    public AnalysisReport withAgentTraceability(List<AgentTraceability> updatedAgentTraceability) {
        return new AnalysisReport(
            schemaVersion,
            analysisId,
            createdAt,
            incidentSummary,
            userNarrative,
            updatedAgentTraceability,
            overallSeverity,
            confidence,
            inputArtifacts,
            parsedArtifacts,
            evidence,
            findings,
            recommendedActions,
            missingData,
            followUpCommands
        );
    }

    public AnalysisReport withUserNarrativeAndTraceability(
        String updatedUserNarrative,
        List<AgentTraceability> updatedAgentTraceability
    ) {
        return new AnalysisReport(
            schemaVersion,
            analysisId,
            createdAt,
            incidentSummary,
            updatedUserNarrative,
            updatedAgentTraceability,
            overallSeverity,
            confidence,
            inputArtifacts,
            parsedArtifacts,
            evidence,
            findings,
            recommendedActions,
            missingData,
            followUpCommands
        );
    }

    public boolean hasUserNarrative() {
        return userNarrative != null && !userNarrative.isBlank();
    }

    public AgentTraceability selectedNarrativeTraceability() {
        return agentTraceability.stream()
            .filter(AgentTraceability::selectedForUserNarrative)
            .findFirst()
            .orElse(null);
    }

    public boolean aiAgentSelectedForUserNarrative() {
        AgentTraceability selectedNarrative = selectedNarrativeTraceability();
        return selectedNarrative != null && usesAiAgent(selectedNarrative.narrativeSource());
    }

    public boolean hasAiAgentBackedUserNarrative() {
        return hasUserNarrative() && aiAgentSelectedForUserNarrative();
    }

    private boolean usesAiAgent(AgentNarrativeSource narrativeSource) {
        return narrativeSource == AgentNarrativeSource.SPECIALIST_AGENT;
    }

}
