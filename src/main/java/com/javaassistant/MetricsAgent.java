package com.javaassistant;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.ChatMemoryProviderSupplier;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

/** Answers questions about the dashboard. Its LLM decides which metric to read. */
public interface MetricsAgent {

    @ChatMemoryProviderSupplier
    static ChatMemory chatMemory(Object memoryId) {
        return MessageWindowChatMemory.withMaxMessages(20);
    }

    @Agent(name = "metricsAgent", description = "Reads dashboard metrics: latency, error rate, database connections, CPU and heap")
    @SystemMessage("""
        You read dashboard metrics. Use the getMetric tool to read them; never guess a value.
        Answer in at most three sentences and give the numbers that matter.
        """)
    @UserMessage("{{metricsQuestion}}")
    String askMetrics(@V("metricsQuestion") String metricsQuestion);
}
