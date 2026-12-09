package com.javaassistant.ai;

import com.javaassistant.EnvConfig;
import dev.langchain4j.model.ollama.OllamaChatModel;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

public final class OllamaChatModelProvider implements ChatModelProviderFactory {

    public static final String ID = "ollama";
    public static final String TRACEABILITY_PROVIDER_ID = "OLLAMA";
    public static final OllamaChatModelProvider INSTANCE = new OllamaChatModelProvider();

    public static final String DEFAULT_OLLAMA_BASE_URL = "http://localhost:11434";
    public static final String DEFAULT_MODEL_NAME = "llama3.2";
    public static final int DEFAULT_CONTEXT_WINDOW_TOKENS = 16384;
    // Local models can take minutes to read a full diagnostic prompt.
    static final int DEFAULT_TIMEOUT_SECONDS = 300;
    private static final double DEFAULT_TEMPERATURE = 0.2d;
    private static final double COMPACT_LOCAL_TEMPERATURE = 0.1d;
    // A full four-section answer takes about 700 to 1,000 tokens; at 700, qwen3:8b was cut off mid-list.
    private static final int DEFAULT_MAX_OUTPUT_TOKENS = 2048;
    private static final int COMPACT_LOCAL_MAX_OUTPUT_TOKENS = 1536;

    private OllamaChatModelProvider() {
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String traceabilityProviderId() {
        return TRACEABILITY_PROVIDER_ID;
    }

    @Override
    public String displayName() {
        return "Ollama";
    }

    @Override
    public List<String> configurationKeys() {
        return List.of();
    }

    @Override
    public String documentedDefaultModelName() {
        return DEFAULT_MODEL_NAME;
    }

    @Override
    public String setupModeDescription() {
        return "Local Ollama runtime";
    }

    @Override
    public List<String> setupGuidance() {
        return List.of(
            "No env file is normally required for Ollama.",
            "Make sure the Ollama service is running and the selected model is available locally.",
            "Run `jtroubleshoot status` if you want to confirm the active model and endpoint."
        );
    }

    @Override
    public ProviderSetupStatus setupStatus(String modelNameOverride) {
        List<ProviderSetupStatus.Check> checks = new ArrayList<>();
        checks.add(ProviderSetupStatus.ready(
            "Ollama endpoint",
            "Using " + EnvConfig.getOrDefault("OLLAMA_BASE_URL", DEFAULT_OLLAMA_BASE_URL) + ". Reachability is checked when analysis runs."
        ));
        checks.add(ProviderSetupStatus.ready("Model selection", "Using " + resolveModelName(modelNameOverride) + "."));
        return ProviderConfigSupport.buildSetupStatus(
            setupModeDescription(),
            checks,
            List.of("Make sure the Ollama service is running before you start an analysis.")
        );
    }

    @Override
    public ConfiguredChatModel createChatModel(String modelNameOverride) {
        // Get configuration from environment variables or use defaults
        String baseUrl = EnvConfig.getOrDefault("OLLAMA_BASE_URL", DEFAULT_OLLAMA_BASE_URL);
        String modelName = resolveModelName(modelNameOverride);
        int contextWindowTokens = EnvConfig.getIntOrDefault("OLLAMA_CONTEXT_WINDOW_TOKENS", DEFAULT_CONTEXT_WINDOW_TOKENS);
        String modelFamily = ConfiguredChatModel.inferModelFamily(modelName);
        boolean compactLocalModel = ModelProfileSupport.isCompactLocalModel(
            traceabilityProviderId(),
            modelName,
            modelFamily
        );
        int maxOutputTokens = EnvConfig.getIntOrDefault(
            "OLLAMA_MAX_OUTPUT_TOKENS",
            compactLocalModel ? COMPACT_LOCAL_MAX_OUTPUT_TOKENS : DEFAULT_MAX_OUTPUT_TOKENS
        );
        double temperature = compactLocalModel ? COMPACT_LOCAL_TEMPERATURE : DEFAULT_TEMPERATURE;

        org.slf4j.Logger httpLogger = ModelTrafficLog.httpLoggerOrNull();
        try {
            // Configure the Ollama Chat Model
            return new ConfiguredChatModel(
                OllamaChatModel.builder()
                    .baseUrl(baseUrl)
                    .modelName(modelName)
                    .temperature(temperature)
                    .numPredict(maxOutputTokens)
                    // Without this, Ollama uses its own small default context and silently drops most of the prompt.
                    .numCtx(contextWindowTokens)
                    .think(resolveThink())
                    .maxRetries(1)
                    .timeout(resolveTimeout())
                    // .supportedCapabilities(RESPONSE_FORMAT_JSON_SCHEMA)
                    .logRequests(httpLogger != null)
                    .logResponses(httpLogger != null)
                    .logger(httpLogger)
                    .build(),
                traceabilityProviderId(),
                displayName(),
                modelName,
                modelFamily,
                contextWindowTokens
            );
        } catch (Exception e) {
            throw new RuntimeException("Failed to create Ollama Chat Model", e);
        }
    }

    /**
     * Thinking models such as qwen3 spend output tokens on hidden reasoning, which can
     * cut the answer off before all required sections are written. Off unless OLLAMA_THINK=true.
     */
    static boolean resolveThink() {
        return Boolean.parseBoolean(EnvConfig.getOrDefault("OLLAMA_THINK", "false").strip());
    }

    /** How long to wait for each Ollama request: OLLAMA_TIMEOUT_SECONDS, or 300 seconds. */
    static Duration resolveTimeout() {
        int seconds = EnvConfig.getIntOrDefault("OLLAMA_TIMEOUT_SECONDS", DEFAULT_TIMEOUT_SECONDS);
        return Duration.ofSeconds(seconds > 0 ? seconds : DEFAULT_TIMEOUT_SECONDS);
    }

    @Override
    public String resolveModelName(String modelNameOverride) {
        if (modelNameOverride != null && !modelNameOverride.isBlank()) {
            return modelNameOverride.strip();
        }
        return EnvConfig.getOrDefault("OLLAMA_MODEL_NAME", DEFAULT_MODEL_NAME);
    }
}
