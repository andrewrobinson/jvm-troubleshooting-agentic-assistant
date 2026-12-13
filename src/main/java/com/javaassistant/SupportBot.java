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
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A hello-world support bot: one coordinator and two agents. The log agent searches the log and an error code
 * catalogue; the metrics agent reads the dashboard metrics.
 * The LLM decides which agent to call, what to ask it, and which tool arguments to use.
 */
public final class SupportBot {

    private static final String DEFAULT_QUESTION = "Why are requests to orders-service failing?";

    private SupportBot() {
    }

    /**
     * The settings that the repeatability experiments switch (see REPEATABILITY_PLAN.md). Each is off by default,
     * which means the bot as it was before the experiments.
     *
     * @param agentMemory       E2: false gives each agent call only the coordinator's question (JTROUBLESHOOT_AGENT_MEMORY)
     * @param searchErrorCodes  E3a: false takes searchErrorCodes away from the log agent (JTROUBLESHOOT_SEARCH_ERROR_CODES)
     * @param explainCodesInLog E3b: true makes searchLogs say what each code means (JTROUBLESHOOT_EXPLAIN_CODES_IN_LOG)
     * @param findProblemsTool  E3c: true gives the log agent the findProblems tool (JTROUBLESHOOT_FIND_PROBLEMS_TOOL)
     */
    record Settings(boolean agentMemory, boolean searchErrorCodes, boolean explainCodesInLog, boolean findProblemsTool) {

        static final Settings DEFAULT = new Settings(true, true, false, false);

        static Settings fromEnvironment() {
            return new Settings(
                envFlag("JTROUBLESHOOT_AGENT_MEMORY", true),
                envFlag("JTROUBLESHOOT_SEARCH_ERROR_CODES", true),
                envFlag("JTROUBLESHOOT_EXPLAIN_CODES_IN_LOG", false),
                envFlag("JTROUBLESHOOT_FIND_PROBLEMS_TOOL", false)
            );
        }
    }

    public static void main(String[] args) {
        boolean modelGiven = args.length >= 2 && args[0].equals("--model");
        String question = String.join(" ", Arrays.asList(args).subList(modelGiven ? 2 : 0, args.length));
        try {
            ask(modelGiven ? args[1] : null, question.isBlank() ? DEFAULT_QUESTION : question);
        } catch (Exception exception) {
            System.err.println("Error: " + exception.getMessage());
            System.exit(1);
        }
    }

    private static void ask(String modelName, String question) throws Exception {
        System.out.println("Question: " + question + "\n");
        String facts = envFlag("JTROUBLESHOOT_FIRST_CALLS")
            ? FirstCalls.asFacts(FirstCalls.run(FirstCalls.calls(ZoneId.systemDefault()), FirstCalls::connect, System.out))
            : "";
        Path dataFolder = EnvConfig.applicationHome().resolve("samples");
        ErrorCodeTools errorCodes = new ErrorCodeTools(
            dataFolder.resolve("error-codes.json"),
            OllamaChatModelProvider.createEmbeddingModel(),
            Double.parseDouble(EnvConfig.getOrDefault("ERROR_CODE_MIN_SCORE", "0.78").strip())
        );
        SupervisorAgent coordinator =
            coordinator(createModel(modelName), dataFolder, errorCodes, Settings.fromEnvironment(), facts, System.out);
        System.out.println("Answer:\n" + coordinator.invoke(question));
    }

    /**
     * Wires the bot together. The data folder holds app.log and metrics.csv.
     *
     * @param facts what the first MCP calls found out (see {@link FirstCalls#asFacts}), or "" for none
     */
    static SupervisorAgent coordinator(
        ChatModel model, Path dataFolder, ErrorCodeTools errorCodes, Settings settings, String facts, PrintStream steps
    ) throws IOException {
        StepPrinter printer = new StepPrinter(steps, model instanceof LoggingChatModel log ? log : null);
        Path logFile = dataFolder.resolve("app.log");
        MetricsTools metrics = new MetricsTools(dataFolder.resolve("metrics.csv"));
        List<Object> logTools = new ArrayList<>(List.of(
            new LogTools(logFile, settings.explainCodesInLog() ? errorCodes : null),
            settings.searchErrorCodes() ? errorCodes : errorCodes.lookupOnly()
        ));
        String logAgentDescription = "Finds errors, warnings and events in the application log, and explains error codes such as ORD-5031";
        if (settings.findProblemsTool()) {
            logTools.add(new ProblemFinder(new LogTools(logFile, errorCodes), metrics));
            logAgentDescription += ". Can also check the whole service at once: log, error codes and the main metrics";
        }
        LogAgent logAgent = AgenticServices.agentBuilder(LogAgent.class)
            .chatModel(model)
            .description(logAgentDescription)
            .systemMessage(logAgentInstructions(settings) + facts)
            .chatMemoryProvider(agentMemory(settings.agentMemory()))
            .tools(logTools.toArray())
            .listener(printer)
            .build();
        MetricsAgent metricsAgent = AgenticServices.agentBuilder(MetricsAgent.class)
            .chatModel(model)
            .chatMemoryProvider(agentMemory(settings.agentMemory()))
            .tools(metrics)
            .listener(printer)
            .build();
        return AgenticServices.supervisorBuilder()
            .chatModel(model)
            .subAgents(logAgent, metricsAgent)
            .supervisorContext("""
                You coordinate a support investigation. Ask each agent a short question in plain words.
                When you have what you need, finish with a response that answers the user: the likely cause,
                the evidence from the log, its error codes and the metrics, and what to do next.
                """ + facts)
            .maxAgentsInvocations(5)
            .responseStrategy(SupervisorResponseStrategy.SUMMARY)
            .build();
    }

    /** The log agent's system message, naming only the tools it has. With the default settings it is the original text. */
    static String logAgentInstructions(Settings settings) {
        StringBuilder text = new StringBuilder("""
            You investigate the log of orders-service. Use the searchLogs tool to read it; never guess what it says.
            The lines do not repeat the service name, so search for levels or words, such as WARN|ERROR.
            """);
        if (settings.findProblemsTool()) {
            text.append("To find out why the service fails or is slow, call findProblems first: it searches the log, "
                + "explains the error codes and reads the main metrics.\n");
        }
        text.append(settings.explainCodesInLog()
            ? "searchLogs explains the error codes it finds. Use lookupErrorCode for a code you are asked about."
            : "When the log shows error codes, use lookupErrorCode to find out what they mean.");
        text.append(settings.searchErrorCodes()
            ? " When you do not know\nthe code, use searchErrorCodes with a few words about the problem.\n"
            : "\n");
        return text.append("Answer in at most four sentences: quote the log lines that matter and explain their error codes.\n")
            .toString();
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
        return envFlag(key, false);
    }

    private static boolean envFlag(String key, boolean otherwise) {
        return Boolean.parseBoolean(EnvConfig.getOrDefault(key, Boolean.toString(otherwise)).strip());
    }
}
