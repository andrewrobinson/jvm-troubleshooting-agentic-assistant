package com.javaassistant;

import com.javaassistant.ai.ConfiguredChatModel;
import com.javaassistant.ai.LoggingChatModel;
import com.javaassistant.ai.ModelTrafficLog;
import com.javaassistant.ai.OllamaChatModelProvider;
import dev.langchain4j.agentic.AgenticServices;
import dev.langchain4j.agentic.supervisor.SupervisorAgent;
import dev.langchain4j.agentic.supervisor.SupervisorResponseStrategy;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * A hello-world support bot: one coordinator and two agents. The log agent searches the log and an error code
 * catalogue; the metrics agent reads the dashboard metrics.
 * The LLM decides which agent to call, what to ask it, and which tool arguments to use.
 */
public final class SupportBot {

    private static final String DEFAULT_QUESTION = "Why are requests to orders-service failing?";

    private SupportBot() {
    }

    public static void main(String[] args) {
        boolean modelGiven = args.length >= 2 && args[0].equals("--model");
        String question = String.join(" ", Arrays.asList(args).subList(modelGiven ? 2 : 0, args.length));
        try {
            ask(modelGiven ? args[1] : null, question.isBlank() ? DEFAULT_QUESTION : question);
        } catch (IOException | RuntimeException exception) {
            System.err.println("Error: " + exception.getMessage());
            System.exit(1);
        }
    }

    private static void ask(String modelName, String question) throws IOException {
        System.out.println("Question: " + question + "\n");
        Path dataFolder = EnvConfig.applicationHome().resolve("samples");
        ErrorCodeTools errorCodes = new ErrorCodeTools(
            dataFolder.resolve("error-codes.json"),
            OllamaChatModelProvider.createEmbeddingModel(),
            Double.parseDouble(EnvConfig.getOrDefault("ERROR_CODE_MIN_SCORE", "0.78").strip())
        );
        boolean agentMemory = Boolean.parseBoolean(EnvConfig.getOrDefault("JTROUBLESHOOT_AGENT_MEMORY", "true").strip());
        SupervisorAgent coordinator = coordinator(createModel(modelName), dataFolder, errorCodes, agentMemory, System.out);
        System.out.println("Answer:\n" + coordinator.invoke(question));
    }

    /** Wires the bot together. The data folder holds app.log and metrics.csv. */
    static SupervisorAgent coordinator(
        ChatModel model, Path dataFolder, ErrorCodeTools errorCodes, boolean agentMemory, PrintStream steps
    ) throws IOException {
        StepPrinter printer = new StepPrinter(steps, model instanceof LoggingChatModel log ? log : null);
        LogAgent logAgent = AgenticServices.agentBuilder(LogAgent.class)
            .chatModel(model)
            .chatMemoryProvider(agentMemory(agentMemory))
            .tools(new LogTools(dataFolder.resolve("app.log")), errorCodes)
            .listener(printer)
            .build();
        MetricsAgent metricsAgent = AgenticServices.agentBuilder(MetricsAgent.class)
            .chatModel(model)
            .chatMemoryProvider(agentMemory(agentMemory))
            .tools(new MetricsTools(dataFolder.resolve("metrics.csv")))
            .listener(printer)
            .build();
        return AgenticServices.supervisorBuilder()
            .chatModel(model)
            .subAgents(logAgent, metricsAgent)
            .supervisorContext("""
                You coordinate a support investigation. Ask each agent a short question in plain words.
                When you have what you need, finish with a response that answers the user: the likely cause,
                the evidence from the log, its error codes and the metrics, and what to do next.
                """)
            .maxAgentsInvocations(5)
            .responseStrategy(SupervisorResponseStrategy.SUMMARY)
            .build();
    }

    /**
     * With memory, each agent remembers its last 20 messages, so a second call to it includes its first answer.
     * Without (JTROUBLESHOOT_AGENT_MEMORY=false), each call sees only the coordinator's question and its own tool results.
     */
    private static ChatMemoryProvider agentMemory(boolean on) {
        return on ? memoryId -> MessageWindowChatMemory.withMaxMessages(20) : null;
    }

    /** The Ollama model, wrapped in a logger when JTROUBLESHOOT_MODEL_LOG or JTROUBLESHOOT_HTTP_LOG is true. */
    private static ChatModel createModel(String modelName) throws IOException {
        boolean logHttp = envFlag("JTROUBLESHOOT_HTTP_LOG");
        if (!logHttp && !envFlag("JTROUBLESHOOT_MODEL_LOG")) {
            return OllamaChatModelProvider.createChatModel(modelName, null).chatModel();
        }
        String file = EnvConfig.getOrDefault("JTROUBLESHOOT_MODEL_LOG_FILE", "target/model-exchanges.log").strip();
        ModelTrafficLog log = ModelTrafficLog.open(Path.of(file));
        System.err.println("Logging model " + (logHttp ? "exchanges and HTTP traffic" : "exchanges") + " to " + log.file());
        ConfiguredChatModel model = OllamaChatModelProvider.createChatModel(modelName, logHttp ? log.httpLogger() : null);
        return LoggingChatModel.wrap(model.chatModel(), log, model.providerLabel(), model.modelName());
    }

    private static boolean envFlag(String key) {
        return Boolean.parseBoolean(EnvConfig.getOrDefault(key, "false").strip());
    }
}
