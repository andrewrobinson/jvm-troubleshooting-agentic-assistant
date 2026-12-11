package com.javaassistant.ai;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Follows one conversation with the LLM, from the prompt to its interpretation, and records which steps were
 * Java's and which were the LLM's. A request that ends with a user message starts a new conversation, because
 * a request that follows a tool call ends with the tool's result. Assumes agents run one after another.
 */
final class ConversationTrail {

    private record ToolOutput(String toolName, String output) {
    }

    /** Enough of an earlier interpretation to recognise it inside a later prompt, which may cut it short. */
    private static final int RECOGNISABLE_LENGTH = 150;

    private final List<String> steps = new ArrayList<>();
    private final List<String> callsNotYetRun = new ArrayList<>();
    private final List<ToolOutput> javaOutputs = new ArrayList<>();
    private final List<String> problemsBeforeInterpretation = new ArrayList<>();
    private final List<String> toolsNotAskedFor = new ArrayList<>();
    private final List<String> resultsNotFromJava = new ArrayList<>();
    private boolean promptQuotesEarlierInterpretation;

    /** Kept for the whole run, across conversations. */
    private final List<String> earlierInterpretations = new ArrayList<>();

    static String kind(AiMessage reply) {
        if (reply == null) {
            return "EMPTY REPLY";
        }
        if (reply.hasToolExecutionRequests()) {
            return hasText(reply.text()) ? "LLM ASKED FOR TOOLS AND WROTE TEXT" : "LLM ASKED FOR TOOLS";
        }
        if (choosesAgent(reply)) {
            return "LLM CHOSE THE NEXT STEP";
        }
        return hasText(reply.text()) ? "LLM INTERPRETATION" : "EMPTY REPLY";
    }

    /** The coordinator replies with JSON that names the next agent, or "done" with the final answer. */
    private static boolean choosesAgent(AiMessage reply) {
        return hasText(reply.text()) && reply.text().contains("\"agentName\"");
    }

    void sending(ChatRequest request) {
        List<ChatMessage> messages = request.messages();
        if (messages.getLast() instanceof UserMessage) {
            startConversation(messages);
        }
        // Only the results after the last AI message are new in this request.
        int lastAi = -1;
        for (int i = 0; i < messages.size(); i++) {
            if (messages.get(i) instanceof AiMessage) {
                lastAi = i;
            }
        }
        for (ChatMessage message : messages.subList(lastAi + 1, messages.size())) {
            if (message instanceof ToolExecutionResultMessage result && !isJavaOutput(result)) {
                resultsNotFromJava.add(result.toolName());
            }
        }
    }

    private void startConversation(List<ChatMessage> messages) {
        steps.clear();
        callsNotYetRun.clear();
        javaOutputs.clear();
        problemsBeforeInterpretation.clear();
        toolsNotAskedFor.clear();
        resultsNotFromJava.clear();

        StringBuilder prompt = new StringBuilder();
        for (ChatMessage message : messages) {
            prompt.append(message instanceof UserMessage user && user.hasSingleText() ? user.singleText() : message).append('\n');
        }
        String flatPrompt = flatten(prompt.toString());
        promptQuotesEarlierInterpretation = earlierInterpretations.stream().anyMatch(flatPrompt::contains);
        steps.add("JAVA  wrote the prompt: " + messages.size() + (messages.size() == 1 ? " message" : " messages")
            + (promptQuotesEarlierInterpretation ? ", quoting an earlier LLM interpretation" : ""));
    }

    /** Returns whether the LLM had asked for this tool. */
    boolean toolRan(String toolName, String output) {
        javaOutputs.add(new ToolOutput(toolName, output));
        boolean askedFor = callsNotYetRun.remove(toolName);
        if (!askedFor) {
            toolsNotAskedFor.add(toolName);
        }
        steps.add("JAVA  ran " + toolName + ": " + (output == null ? 0 : output.length()) + " characters of output");
        return askedFor;
    }

    boolean isJavaOutput(ToolExecutionResultMessage result) {
        return javaOutputs.stream().anyMatch(java ->
            Objects.equals(java.toolName(), result.toolName()) && Objects.equals(java.output(), result.text()));
    }

    /** Records the reply. Returns the "who did what" text when the reply is the interpretation, or null otherwise. */
    String received(int exchange, ChatResponse response) {
        AiMessage reply = response.aiMessage();
        if (reply != null && reply.hasToolExecutionRequests()) {
            for (ToolExecutionRequest call : reply.toolExecutionRequests()) {
                callsNotYetRun.add(call.name());
                steps.add("LLM   asked for " + call.name() + " " + call.arguments() + " (exchange " + exchange + ")");
            }
            if (hasText(reply.text())) {
                problemsBeforeInterpretation.add("it also wrote text in exchange " + exchange);
            }
            if (hasText(reply.thinking())) {
                problemsBeforeInterpretation.add("it also wrote thinking in exchange " + exchange);
            }
            return null;
        }
        if (reply == null || !hasText(reply.text())) {
            steps.add("LLM   sent an empty reply (exchange " + exchange + ")");
            return null;
        }

        if (choosesAgent(reply)) {
            return "  LLM   chose the next step: " + flatten(reply.text()) + "\n";
        }

        steps.add("LLM   wrote its interpretation: " + reply.text().length() + " characters (exchange " + exchange + ")");
        String flatReply = flatten(reply.text());
        earlierInterpretations.add(flatReply.substring(0, Math.min(RECOGNISABLE_LENGTH, flatReply.length())));

        StringBuilder text = new StringBuilder();
        for (int i = 0; i < steps.size(); i++) {
            text.append("  ").append(i + 1).append(". ").append(steps.get(i)).append('\n');
        }
        check(text, "Before its interpretation, the LLM returned nothing but tool calls", problemsBeforeInterpretation);
        check(text, "Java ran only tools the LLM had asked for", toolsNotAskedFor);
        check(text, "Every tool result the LLM received is exactly what Java produced", resultsNotFromJava);
        check(text, "The prompt quotes no earlier LLM interpretation",
            promptQuotesEarlierInterpretation ? List.of("it does") : List.of());
        return text.toString();
    }

    private static void check(StringBuilder text, String claim, List<String> problems) {
        text.append("  ").append(problems.isEmpty() ? "YES" : "NO ").append("  ").append(claim);
        if (!problems.isEmpty()) {
            text.append(" (").append(String.join("; ", problems)).append(')');
        }
        text.append('\n');
    }

    private static String flatten(String text) {
        return text.replaceAll("\\s+", " ").strip();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
