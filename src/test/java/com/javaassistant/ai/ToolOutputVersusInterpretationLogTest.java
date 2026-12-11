package com.javaassistant.ai;

import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Checks that the model log separates what Java produced from what the LLM wrote. */
class ToolOutputVersusInterpretationLogTest {

    private static final String ONLY_TOOL_CALLS = "Before its interpretation, the LLM returned nothing but tool calls";
    private static final String ONLY_REQUESTED = "Java ran only tools the LLM had asked for";
    private static final String EXACT_RESULTS = "Every tool result the LLM received is exactly what Java produced";

    @TempDir
    Path tempDir;

    @Test
    void marksTheCoordinatorsChoiceOfAgent() throws Exception {
        Path file = tempDir.resolve("model.log");
        try (LoggingChatModel model = logging(replies(AiMessage.from("{\"agentName\": \"logAgent\"}")), file)) {
            model.chat(ChatRequest.builder().messages(UserMessage.from("Why?")).build());
        }

        String log = Files.readString(file);
        assertTrue(log.contains("| LLM CHOSE THE NEXT STEP |"), log);
        assertTrue(log.contains("LLM   chose the next step: {\"agentName\": \"logAgent\"}"), log);
    }

    @Test
    void startsAgainWhenAPromptFollowsEarlierMessages() throws Exception {
        Path file = tempDir.resolve("model.log");
        AiMessage first = AiMessage.from("Summary: the pool is full");
        try (LoggingChatModel model = logging(replies(first, AiMessage.from("Summary: done")), file)) {
            model.chat(ChatRequest.builder().messages(UserMessage.from("Analyze.")).build());
            model.chat(ChatRequest.builder().messages(UserMessage.from("Analyze."), first, UserMessage.from("And now?")).build());
        }

        String last = Files.readString(file).split("WHO DID WHAT")[2];
        assertTrue(last.contains("1. JAVA  wrote the prompt: 3 messages, quoting an earlier LLM interpretation"), last);
        assertTrue(last.contains("2. LLM   wrote its interpretation"), last);
    }

    @Test
    void saysNoWhenTheLlmWritesTextAlongsideAToolCall() throws Exception {
        String log = runByHand(AiMessage.from("I already suspect a leak.", List.of(call())), "real output");

        assertTrue(log.contains("LLM ASKED FOR TOOLS AND WROTE TEXT"), log);
        assertTrue(log.contains("NO   " + ONLY_TOOL_CALLS + " (it also wrote text in exchange 1)"), log);
        assertTrue(log.contains("YES  " + EXACT_RESULTS), log);
    }

    @Test
    void saysNoWhenAToolResultIsNotWhatJavaProduced() throws Exception {
        String log = runByHand(AiMessage.from(List.of(call())), "changed output");

        assertTrue(log.contains("NO   " + EXACT_RESULTS + " (getMetric)"), log);
        assertTrue(log.contains("YES  " + ONLY_TOOL_CALLS), log);
    }

    @Test
    void saysNoWhenJavaRunsAToolTheLlmDidNotAskFor() throws Exception {
        Path file = tempDir.resolve("model.log");
        try (LoggingChatModel model = logging(replies(AiMessage.from("Summary: done")), file)) {
            model.toolRan("getMetric", "summary", "earlier output");
            model.chat(ChatRequest.builder().messages(UserMessage.from("Analyze.")).build());
        }
        assertTrue(Files.readString(file).contains("NOT asked for by the LLM"));

        Path second = tempDir.resolve("second.log");
        try (LoggingChatModel model = logging(replies(AiMessage.from(List.of(call())), AiMessage.from("Summary: done")), second)) {
            model.chat(ChatRequest.builder().messages(UserMessage.from("Analyze.")).build());
            model.toolRan("getMetric", "summary", "real output");
            model.toolRan("searchLogs", "", "extra output");
            model.chat(followUp(AiMessage.from(List.of(call())), "real output"));
        }
        String log = Files.readString(second);
        assertTrue(log.contains("NO   " + ONLY_REQUESTED + " (searchLogs)"), log);
    }

    /** One tool call, then an interpretation, with the tool result sent back given by the test. */
    private String runByHand(AiMessage firstReply, String resultSentBack) throws Exception {
        Path file = tempDir.resolve("model.log");
        try (LoggingChatModel model = logging(replies(firstReply, AiMessage.from("Summary: done")), file)) {
            model.chat(ChatRequest.builder().messages(UserMessage.from("Analyze.")).build());
            model.toolRan("getMetric", "summary", "real output");
            model.chat(followUp(firstReply, resultSentBack));
        }
        return Files.readString(file);
    }

    private static ChatRequest followUp(AiMessage firstReply, String result) {
        return ChatRequest.builder()
            .messages(UserMessage.from("Analyze."), firstReply, ToolExecutionResultMessage.from("call-1", "getMetric", result))
            .build();
    }

    private static ToolExecutionRequest call() {
        return ToolExecutionRequest.builder().id("call-1").name("getMetric").arguments("{\"name\":\"cpu_percent\"}").build();
    }

    private static ChatModel replies(AiMessage... replies) {
        Deque<AiMessage> remaining = new ArrayDeque<>(List.of(replies));
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                return ChatResponse.builder().aiMessage(remaining.removeFirst()).build();
            }
        };
    }

    private static LoggingChatModel logging(ChatModel delegate, Path file) throws Exception {
        return LoggingChatModel.wrap(delegate, ModelTrafficLog.open(file), "Test", "fake-model");
    }
}
