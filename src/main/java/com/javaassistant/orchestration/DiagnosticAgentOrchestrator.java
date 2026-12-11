package com.javaassistant.orchestration;

import com.javaassistant.agents.GCLogAgent;
import com.javaassistant.ai.ConfiguredChatModel;
import com.javaassistant.ai.ModelProfileSupport;
import com.javaassistant.assessment.AssessmentResult;
import com.javaassistant.assessment.GcLogArtifactAssessor;
import com.javaassistant.context.DiagnosticContextIndexer;
import com.javaassistant.context.IndexedArtifactDiagnosticContext;
import com.javaassistant.diagnostics.AgentNarrativeSource;
import com.javaassistant.diagnostics.AgentQualityGateResult;
import com.javaassistant.diagnostics.AgentTraceability;
import com.javaassistant.diagnostics.AnalysisReport;
import com.javaassistant.diagnostics.Evidence;
import com.javaassistant.diagnostics.Finding;
import com.javaassistant.diagnostics.InputArtifact;
import com.javaassistant.diagnostics.ModelExecutionTraceability;
import com.javaassistant.diagnostics.ParsedArtifact;
import com.javaassistant.parse.GcLogArtifactParser;
import com.javaassistant.report.AnalysisReportAssembler;
import dev.langchain4j.agentic.AgenticServices;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs the analysis of one GC log. Java parses the file, applies its rules and builds the prompt. The GC agent then
 * calls tools and writes its interpretation, and the quality gates decide whether that text is shown.
 */
public class DiagnosticAgentOrchestrator {

    private static final String STAGE_ID = "single-artifact-specialist-analysis";
    private static final String AGENT_NAME = "GCLogAgent";
    private static final String AGENT_TEMPLATE_VERSION = "v1";

    private final GcLogArtifactParser parser;
    private final GcLogArtifactAssessor assessor;
    private final AnalysisReportAssembler reportAssembler;
    private final ConfiguredChatModel configuredChatModel;
    private final DiagnosticContextIndexer contextIndexer;
    private final AgentDiagnosticContextBuilder contextBuilder = new AgentDiagnosticContextBuilder();
    private final AgentQualityGateEvaluator qualityGateEvaluator = new AgentQualityGateEvaluator();
    private final boolean compactLocalModel;

    public DiagnosticAgentOrchestrator(
        GcLogArtifactParser parser,
        GcLogArtifactAssessor assessor,
        AnalysisReportAssembler reportAssembler,
        ConfiguredChatModel configuredChatModel
    ) {
        this.parser = parser;
        this.assessor = assessor;
        this.reportAssembler = reportAssembler;
        this.configuredChatModel = configuredChatModel;
        this.contextIndexer = new DiagnosticContextIndexer(
            DiagnosticContextIndexer.StartingContextBudget.forModel(
                configuredChatModel.providerId(),
                configuredChatModel.modelName(),
                configuredChatModel.modelFamily(),
                configuredChatModel.approximateContextWindowTokens()
            )
        );
        this.compactLocalModel = ModelProfileSupport.isCompactLocalModel(
            configuredChatModel.providerId(),
            configuredChatModel.modelName(),
            configuredChatModel.modelFamily()
        );
    }

    public AnalysisReport analyze(InputArtifact artifact) {
        // Java only: facts, rule findings, and the context the prompt and the tools draw on.
        ParsedArtifact parsedArtifact = parser.parse(artifact);
        AssessmentResult assessmentResult = assessor.evaluate(parsedArtifact);
        AnalysisReport baseReport = reportAssembler.assemble(artifact, parsedArtifact, assessmentResult);
        IndexedArtifactDiagnosticContext indexedContext = contextIndexer.index(artifact, parsedArtifact);
        String prompt = contextBuilder.buildSingleArtifactContext(artifact, indexedContext);

        // The LLM: tool calls, then its interpretation. LangChain4j runs the loop inside agent.analyze().
        AgentToolRuntime.Session toolSession = AgentToolRuntime.createSession(
            "single-artifact",
            compactLocalModel
                ? AgentToolRuntime.ToolBudget.analyzeCompactLocal()
                : AgentToolRuntime.ToolBudget.analyze(),
            toolContexts(artifact, indexedContext)
        );
        AgentReply reply = askAgent(toolSession, prompt);

        // Java only: decide whether to show the interpretation.
        List<String> evidenceIds = evidenceIds(parsedArtifact.evidence(), assessmentResult.findings());
        ModelExecutionTraceability modelExecution =
            configuredChatModel.executionTraceability(AGENT_NAME + ".analyze", AGENT_TEMPLATE_VERSION);
        List<AgentQualityGateResult> qualityGates = qualityGateEvaluator.evaluate(
            reply.narrative(),
            signalPhrases(assessmentResult.findings(), parsedArtifact.evidence()),
            evidenceIds,
            assessmentResult.missingData(),
            List.of(indexedContext.diagnosticContext().coverage()),
            toolSession.toolInvocations(),
            modelExecution,
            reply.failureDetail()
        );
        boolean accepted = hasText(reply.narrative()) && qualityGateEvaluator.passesBlockingGates(qualityGates);
        List<AgentTraceability> traceability = List.of(new AgentTraceability(
            STAGE_ID,
            AGENT_NAME,
            AgentNarrativeSource.SPECIALIST_AGENT,
            artifact.type(),
            List.of(artifact.metadata().sourcePath()),
            evidenceIds,
            accepted,
            qualityGates,
            toolSession.toolInvocations(),
            modelExecution
        ));
        if (!accepted) {
            return baseReport.withAgentTraceability(traceability);
        }
        AnalysisReport report = baseReport.withUserNarrativeAndTraceability(reply.narrative(), traceability);
        String preferredSummary = preferredIncidentSummary(report.userNarrative());
        return hasText(preferredSummary) ? report.withIncidentSummary(preferredSummary) : report;
    }

    private AgentReply askAgent(AgentToolRuntime.Session toolSession, String prompt) {
        GCLogAgent agent = AgenticServices.agentBuilder(GCLogAgent.class)
            .chatModel(configuredChatModel.chatModel())
            .build();
        try {
            String response = AgentToolRuntime.withSession(toolSession, () -> agent.analyze(prompt));
            return hasText(response)
                ? new AgentReply(response.strip(), null)
                : new AgentReply(null, "The AI model returned an empty response.");
        } catch (RuntimeException exception) {
            // Leave the report without a user narrative if the agent path is unavailable.
            return new AgentReply(null, summarizeInvocationFailure(exception));
        }
    }

    /** The names the LLM can use for the file in a tool call. */
    private Map<String, IndexedArtifactDiagnosticContext> toolContexts(
        InputArtifact artifact,
        IndexedArtifactDiagnosticContext indexedContext
    ) {
        Map<String, IndexedArtifactDiagnosticContext> contexts = new LinkedHashMap<>();
        contexts.put("current", indexedContext);
        contexts.put(artifact.metadata().sourcePath(), indexedContext);
        contexts.put(artifact.metadata().displayName(), indexedContext);
        contexts.put("primary", indexedContext);
        return contexts;
    }

    private String preferredIncidentSummary(String narrative) {
        if (!hasText(narrative)) {
            return null;
        }

        boolean inSummary = false;
        StringBuilder summary = new StringBuilder();
        for (String line : narrative.split("\\R")) {
            String trimmed = line.strip();
            if (!inSummary) {
                if (trimmed.startsWith("Summary:")) {
                    inSummary = true;
                    String inlineSummary = trimmed.substring("Summary:".length()).strip();
                    if (!inlineSummary.isEmpty()) {
                        summary.append(inlineSummary);
                    }
                }
                continue;
            }
            if (trimmed.isEmpty()) {
                continue;
            }
            if (isNarrativeSectionHeader(trimmed)) {
                break;
            }
            if (summary.length() > 0) {
                summary.append(' ');
            }
            summary.append(trimmed);
        }

        return summary.length() == 0 ? null : summary.toString();
    }

    private boolean isNarrativeSectionHeader(String line) {
        return "Key metrics:".equals(line)
            || "Likely issues:".equals(line)
            || "Recommended actions:".equals(line);
    }

    private String summarizeInvocationFailure(RuntimeException exception) {
        Throwable rootCause = exception;
        while (rootCause.getCause() != null && rootCause.getCause() != rootCause) {
            rootCause = rootCause.getCause();
        }
        String message = hasText(exception.getMessage()) ? exception.getMessage() : rootCause.getMessage();
        if (!hasText(message)) {
            message = rootCause.getClass().getSimpleName();
        }
        return message.replace('\n', ' ').replace('\r', ' ').trim();
    }

    private List<String> evidenceIds(List<Evidence> evidence, List<Finding> findings) {
        List<String> ids = new ArrayList<>();
        evidence.stream()
            .map(Evidence::id)
            .filter(this::hasText)
            .forEach(ids::add);
        findings.stream()
            .flatMap(finding -> finding.evidenceIds().stream())
            .filter(this::hasText)
            .forEach(ids::add);
        return ids.stream().distinct().toList();
    }

    private List<String> signalPhrases(List<Finding> findings, List<Evidence> evidence) {
        List<String> phrases = new ArrayList<>();
        findings.stream()
            .map(Finding::title)
            .filter(this::hasText)
            .forEach(phrases::add);
        evidence.stream()
            .map(Evidence::label)
            .filter(this::hasText)
            .forEach(phrases::add);
        evidence.stream()
            .map(Evidence::id)
            .filter(this::hasText)
            .forEach(phrases::add);
        return phrases.stream().distinct().limit(12).toList();
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private record AgentReply(String narrative, String failureDetail) { }
}
