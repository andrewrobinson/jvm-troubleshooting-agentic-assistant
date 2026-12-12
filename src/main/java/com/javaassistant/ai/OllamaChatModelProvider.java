package com.javaassistant.ai;

import com.javaassistant.EnvConfig;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.ollama.OllamaEmbeddingModel;
import java.time.Duration;

/**
 * Builds the Ollama chat and embedding models from the OLLAMA_ settings.
 */
public final class OllamaChatModelProvider {

    public static final String PROVIDER_ID = "OLLAMA";
    public static final String DEFAULT_OLLAMA_BASE_URL = "http://localhost:11434";
    public static final String DEFAULT_MODEL_NAME = "qwen3:8b";
    public static final String DEFAULT_EMBEDDING_MODEL_NAME = "nomic-embed-text";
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

    /** httpLogger receives the raw HTTP traffic; pass null to leave it out. */
    public static ConfiguredChatModel createChatModel(String modelNameOverride, org.slf4j.Logger httpLogger) {
        String baseUrl = EnvConfig.getOrDefault("OLLAMA_BASE_URL", DEFAULT_OLLAMA_BASE_URL);
        String modelName = resolveModelName(modelNameOverride);
        int contextWindowTokens = EnvConfig.getIntOrDefault("OLLAMA_CONTEXT_WINDOW_TOKENS", DEFAULT_CONTEXT_WINDOW_TOKENS);
        String modelFamily = ConfiguredChatModel.inferModelFamily(modelName);
        boolean compactLocalModel = ModelProfileSupport.isCompactLocalModel(
            PROVIDER_ID,
            modelName,
            modelFamily
        );
        int maxOutputTokens = EnvConfig.getIntOrDefault(
            "OLLAMA_MAX_OUTPUT_TOKENS",
            compactLocalModel ? COMPACT_LOCAL_MAX_OUTPUT_TOKENS : DEFAULT_MAX_OUTPUT_TOKENS
        );
        double temperature = resolveTemperature(compactLocalModel ? COMPACT_LOCAL_TEMPERATURE : DEFAULT_TEMPERATURE);
        String seed = EnvConfig.getOrDefault("OLLAMA_SEED", "").strip();
        String topK = EnvConfig.getOrDefault("OLLAMA_TOP_K", "").strip();

        try {
            return new ConfiguredChatModel(
                OllamaChatModel.builder()
                    .baseUrl(baseUrl)
                    .modelName(modelName)
                    .temperature(temperature)
                    // Unset means Ollama's own default: a random seed and topK 40.
                    .seed(seed.isEmpty() ? null : Integer.parseInt(seed))
                    .topK(topK.isEmpty() ? null : Integer.parseInt(topK))
                    .numPredict(maxOutputTokens)
                    // Without this, Ollama uses its own small default context and silently drops most of the prompt.
                    .numCtx(contextWindowTokens)
                    .think(resolveThink())
                    .maxRetries(1)
                    .timeout(resolveTimeout())
                    .logRequests(httpLogger != null)
                    .logResponses(httpLogger != null)
                    .logger(httpLogger)
                    .build(),
                PROVIDER_ID,
                "Ollama",
                modelName,
                modelFamily,
                contextWindowTokens
            );
        } catch (Exception e) {
            throw new RuntimeException("Failed to create Ollama Chat Model", e);
        }
    }

    /** OLLAMA_TEMPERATURE, or the given default. 0 always picks the most likely next word. */
    static double resolveTemperature(double defaultTemperature) {
        String value = EnvConfig.getOrDefault("OLLAMA_TEMPERATURE", "").strip();
        return value.isEmpty() ? defaultTemperature : Double.parseDouble(value);
    }

    /** The model that turns text into vectors: OLLAMA_EMBEDDING_MODEL_NAME, or nomic-embed-text. */
    public static EmbeddingModel createEmbeddingModel() {
        return OllamaEmbeddingModel.builder()
            .baseUrl(EnvConfig.getOrDefault("OLLAMA_BASE_URL", DEFAULT_OLLAMA_BASE_URL))
            .modelName(EnvConfig.getOrDefault("OLLAMA_EMBEDDING_MODEL_NAME", DEFAULT_EMBEDDING_MODEL_NAME).strip())
            .timeout(resolveTimeout())
            .maxRetries(1)
            .build();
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

    private static String resolveModelName(String modelNameOverride) {
        if (modelNameOverride != null && !modelNameOverride.isBlank()) {
            return modelNameOverride.strip();
        }
        return EnvConfig.getOrDefault("OLLAMA_MODEL_NAME", DEFAULT_MODEL_NAME);
    }
}
