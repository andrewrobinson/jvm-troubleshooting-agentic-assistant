package com.javaassistant;

import com.javaassistant.ai.ConfiguredChatModel;
import com.javaassistant.ai.LoggingChatModel;
import com.javaassistant.ai.ModelTrafficLog;
import com.javaassistant.ai.OllamaChatModelProvider;
import com.javaassistant.diagnostics.AgentQualityGateResult;
import com.javaassistant.diagnostics.AgentQualityGateStatus;
import com.javaassistant.diagnostics.AnalysisReport;
import com.javaassistant.diagnostics.InputArtifact;
import com.javaassistant.orchestration.AgentToolRuntime;
import com.javaassistant.report.JsonReportRenderer;
import com.javaassistant.report.UserConsoleReportRenderer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Command line: {@code jtroubleshoot [--model <name>] analyze <gc-log>}.
 */
public final class JVMTroubleshooter {

    private static final String USAGE = "Usage: jtroubleshoot [--model <ollama-model>] analyze <gc-log>";

    private JVMTroubleshooter() {
    }

    public static void main(String[] args) {
        System.exit(run(args));
    }

    static int run(String[] args) {
        String modelName = null;
        int next = 0;
        if (args.length >= 2 && args[0].equals("--model")) {
            modelName = args[1];
            next = 2;
        }
        if (args.length != next + 2 || !args[next].equals("analyze")) {
            System.err.println(USAGE);
            return 2;
        }
        try {
            return analyze(Path.of(args[next + 1]), modelName);
        } catch (IOException | RuntimeException exception) {
            System.err.println("Error: " + exception.getMessage());
            return 1;
        }
    }

    private static int analyze(Path gcLog, String modelName) throws IOException {
        InputArtifact artifact = DiagnosticRuntimeFactory.artifactLoader().load(gcLog);
        ConfiguredChatModel model = createModel(modelName);
        AnalysisReport report = DiagnosticRuntimeFactory.diagnosticAgentOrchestrator(model).analyze(artifact);
        if (!report.hasAiAgentBackedUserNarrative()) {
            System.out.println("AI agent analysis is unavailable right now. No troubleshooting analysis was shown or saved.");
            System.out.println("       Why it was held back: " + heldBackReason(report));
            System.out.println("       Model: " + model.modelName());
            return 0;
        }
        System.out.println("GC Log Analysis:\n\n" + new UserConsoleReportRenderer().render(report) + "\n");
        System.out.println("Saved report: " + save(report));
        return 0;
    }

    /** The detail of the first failed quality gate. A failed model call also ends up here, as "response-not-empty". */
    static String heldBackReason(AnalysisReport report) {
        return report.agentTraceability().stream()
            .flatMap(trace -> trace.qualityGates().stream())
            .filter(gate -> gate.status() == AgentQualityGateStatus.FAILED)
            .map(AgentQualityGateResult::detail)
            .findFirst()
            .orElse("The model did not produce an acceptable answer.");
    }

    private static Path save(AnalysisReport report) throws IOException {
        Path folder = reportFolder().resolve(report.analysisId());
        Files.createDirectories(folder);
        return Files.writeString(folder.resolve("report.json"), new JsonReportRenderer().render(report));
    }

    private static Path reportFolder() {
        Path home = EnvConfig.applicationHome();
        return home.resolve(EnvConfig.getOrDefault("ANALYSIS_REPORT_DIR", "target/analysis-reports"));
    }

    /** The Ollama model, wrapped in a logger when JTROUBLESHOOT_MODEL_LOG or JTROUBLESHOOT_HTTP_LOG is true. */
    private static ConfiguredChatModel createModel(String modelName) throws IOException {
        boolean logHttp = envFlag("JTROUBLESHOOT_HTTP_LOG");
        if (!logHttp && !envFlag("JTROUBLESHOOT_MODEL_LOG")) {
            return OllamaChatModelProvider.createChatModel(modelName, null);
        }
        ModelTrafficLog log = ModelTrafficLog.open(modelLogFile());
        ConfiguredChatModel model = OllamaChatModelProvider.createChatModel(modelName, logHttp ? log.httpLogger() : null);
        System.err.println("Logging model " + (logHttp ? "exchanges and HTTP traffic" : "exchanges") + " to " + log.file());
        LoggingChatModel loggingModel =
            LoggingChatModel.wrap(model.chatModel(), log, model.providerLabel(), model.modelName());
        AgentToolRuntime.setToolOutputListener(loggingModel::toolRan);
        return new ConfiguredChatModel(
            loggingModel,
            model.providerId(),
            model.providerLabel(),
            model.modelName(),
            model.modelFamily(),
            model.approximateContextWindowTokens()
        );
    }

    /** JTROUBLESHOOT_MODEL_LOG_FILE, or model-exchanges.log in the report folder. */
    private static Path modelLogFile() {
        String configuredFile = EnvConfig.getOrDefault("JTROUBLESHOOT_MODEL_LOG_FILE", "").strip();
        return configuredFile.isEmpty() ? reportFolder().resolve("model-exchanges.log") : Path.of(configuredFile);
    }

    private static boolean envFlag(String key) {
        return Boolean.parseBoolean(EnvConfig.getOrDefault(key, "false").strip());
    }
}
