package com.javaassistant.ai;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Wraps a chat model and writes every request and response to the model traffic log
 * ({@link ModelTrafficLog}). Turned on with JTROUBLESHOOT_MODEL_LOG=true; see JVMTroubleshooter.
 *
 * <p>Each exchange is a timestamped "SENDING TO LLM" line followed by the messages sent,
 * then a timestamped "RECEIVED FROM LLM" line followed by the reply. Each multi-line text is
 * wrapped in triple quotes. A request resends the whole conversation each time; messages
 * already logged in an earlier request are named but not repeated.
 *
 * <p>The log also says who produced each part. Tool output is logged as "JAVA TOOL OUTPUT" when the
 * Java method runs (see {@link #toolRan}), and each reply is marked as a request for tools or as the
 * LLM's interpretation. After each interpretation, a "WHO DID WHAT" block lists the steps that led to
 * it, with checks made from what was actually sent, run and received ({@link ConversationTrail}).
 */
public final class LoggingChatModel implements ChatModel, AutoCloseable {

    private final ChatModel delegate;
    private final ModelTrafficLog log;
    private final String modelLabel;
    private int exchangeCount;
    /** Messages already written to the log, by position, with the exchange that first sent them. */
    private final List<LoggedMessage> loggedMessages = new ArrayList<>();

    private final ConversationTrail trail = new ConversationTrail();

    private record LoggedMessage(ChatMessage message, int exchange) {
    }

    private LoggingChatModel(ChatModel delegate, ModelTrafficLog log, String modelLabel) {
        this.delegate = delegate;
        this.log = log;
        this.modelLabel = modelLabel;
    }

    /**
     * Wraps the model so that its exchanges are appended to the log. Closing the wrapper closes the log.
     */
    public static LoggingChatModel wrap(ChatModel delegate, ModelTrafficLog log, String providerLabel, String modelName) {
        String modelLabel = providerLabel + " / " + modelName;
        log.write("\n" + now() + "  RUN STARTED  " + modelLabel + "\n");
        return new LoggingChatModel(delegate, log, modelLabel);
    }

    /** Opens logFile and wraps the model so that its exchanges are appended to it. */
    public static LoggingChatModel wrap(ChatModel delegate, Path logFile, String providerLabel, String modelName) throws IOException {
        return wrap(delegate, ModelTrafficLog.open(logFile), providerLabel, modelName);
    }

    public ChatModel delegate() {
        return delegate;
    }

    /** Logs the output of a Java tool method at the moment it runs, before it is sent to the LLM. */
    public synchronized void toolRan(String toolName, String artifactRef, String request, String output) {
        boolean askedFor = trail.toolRan(toolName, output);
        log.write(now() + "  JAVA TOOL OUTPUT  " + toolName
            + " | artifactRef: " + artifactRef + " | request: " + request
            + " | " + (askedFor ? "asked for by the LLM in exchange " + exchangeCount : "NOT asked for by the LLM") + "\n"
            + quoted(output) + "\n");
    }

    @Override
    public synchronized ChatResponse chat(ChatRequest request) {
        int exchange = ++exchangeCount;
        trail.sending(request);
        log.write(describeRequest(exchange, request));
        long start = System.nanoTime();
        try {
            ChatResponse response = delegate.chat(request);
            log.write(describeResponse(exchange, response, elapsedMillis(start)));
            String whoDidWhat = trail.received(exchange, response);
            if (whoDidWhat != null) {
                log.write(now() + "  WHO DID WHAT  up to exchange " + exchange + "\n" + whoDidWhat);
            }
            return response;
        } catch (RuntimeException exception) {
            log.write(now() + "  FAILED  exchange " + exchange + " | after " + elapsedMillis(start) + " ms\n"
                + quoted(exception.toString()) + "\n");
            throw exception;
        }
    }

    @Override
    public ChatResponse doChat(ChatRequest request) {
        return delegate.doChat(request);
    }

    @Override
    public ChatRequestParameters defaultRequestParameters() {
        return delegate.defaultRequestParameters();
    }

    @Override
    public List<ChatModelListener> listeners() {
        return delegate.listeners();
    }

    @Override
    public ModelProvider provider() {
        return delegate.provider();
    }

    @Override
    public Set<Capability> supportedCapabilities() {
        return delegate.supportedCapabilities();
    }

    @Override
    public void close() {
        log.close();
        if (delegate instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // Best-effort cleanup, as in ConfiguredChatModel.closeQuietly.
            }
        }
    }

    private String describeRequest(int exchange, ChatRequest request) {
        List<ChatMessage> messages = request.messages();
        StringBuilder text = new StringBuilder();
        text.append(now()).append("  SENDING TO LLM  exchange ").append(exchange)
            .append(" | ").append(modelLabel)
            .append(" | ").append(messages.size()).append(messages.size() == 1 ? " message" : " messages");
        List<ToolSpecification> tools = request.toolSpecifications();
        if (tools != null && !tools.isEmpty()) {
            text.append(" | tools offered: ").append(String.join(", ", tools.stream().map(ToolSpecification::name).toList()));
        }
        text.append('\n');

        for (int i = 0; i < messages.size(); i++) {
            ChatMessage message = messages.get(i);
            String heading = "message " + (i + 1) + ", " + role(message);
            if (i < loggedMessages.size() && loggedMessages.get(i).message().equals(message)) {
                text.append(heading).append(": same as sent in exchange ").append(loggedMessages.get(i).exchange()).append('\n');
                continue;
            }
            LoggedMessage logged = new LoggedMessage(message, exchange);
            if (i < loggedMessages.size()) {
                loggedMessages.set(i, logged);
            } else {
                loggedMessages.add(logged);
            }
            if (message instanceof ToolExecutionResultMessage result && trail.isJavaOutput(result)) {
                text.append(heading).append(": exactly the JAVA TOOL OUTPUT logged above\n");
                continue;
            }
            text.append(heading).append(":\n").append(body(message)).append('\n');
        }
        return text.toString();
    }

    private String describeResponse(int exchange, ChatResponse response, long elapsedMillis) {
        StringBuilder text = new StringBuilder();
        text.append(now()).append("  RECEIVED FROM LLM  exchange ").append(exchange)
            .append(" | ").append(ConversationTrail.kind(response.aiMessage()))
            .append(" | after ").append(elapsedMillis).append(" ms");
        if (response.finishReason() != null) {
            text.append(" | finish: ").append(response.finishReason());
        }
        TokenUsage usage = response.tokenUsage();
        if (usage != null) {
            text.append(" | tokens in: ").append(usage.inputTokenCount()).append(", out: ").append(usage.outputTokenCount());
        }
        text.append('\n').append(body(response.aiMessage())).append('\n');
        return text.toString();
    }

    private static String role(ChatMessage message) {
        if (message instanceof SystemMessage) {
            return "SYSTEM";
        }
        if (message instanceof UserMessage) {
            return "USER";
        }
        if (message instanceof AiMessage) {
            return "AI";
        }
        if (message instanceof ToolExecutionResultMessage result) {
            return "TOOL RESULT from " + result.toolName();
        }
        return String.valueOf(message.type());
    }

    /** The message's content: tool calls as single lines, text in triple quotes. */
    private static String body(ChatMessage message) {
        if (message == null) {
            return "(no message)";
        }
        if (message instanceof SystemMessage system) {
            return quoted(system.text());
        }
        if (message instanceof UserMessage user) {
            StringBuilder text = new StringBuilder();
            for (Content content : user.contents()) {
                text.append(content instanceof TextContent textContent ? textContent.text() : content.toString());
            }
            return quoted(text.toString());
        }
        if (message instanceof ToolExecutionResultMessage result) {
            return quoted(result.text());
        }
        if (message instanceof AiMessage ai) {
            List<String> parts = new ArrayList<>();
            if (ai.thinking() != null && !ai.thinking().isBlank()) {
                parts.add("thinking:\n" + quoted(ai.thinking()));
            }
            if (ai.hasToolExecutionRequests()) {
                for (ToolExecutionRequest call : ai.toolExecutionRequests()) {
                    parts.add("tool call: " + call.name() + " " + call.arguments());
                }
            }
            if (ai.text() != null && !ai.text().isBlank()) {
                parts.add("text:\n" + quoted(ai.text()));
            }
            return parts.isEmpty() ? "(empty reply)" : String.join("\n", parts);
        }
        return quoted(message.toString());
    }

    private static String quoted(String text) {
        return ModelTrafficLog.quoted(text);
    }

    private static String now() {
        return ModelTrafficLog.now();
    }

    private static long elapsedMillis(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

}
