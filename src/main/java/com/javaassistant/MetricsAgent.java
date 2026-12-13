package com.javaassistant;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

/**
 * Answers questions about the dashboard. Its LLM decides which metric to read.
 * SupportBot gives its system message, so that facts worked out by Java can be added to it.
 */
public interface MetricsAgent {

    @Agent(name = "metricsAgent", description = "Reads dashboard metrics: latency, error rate, database connections, CPU and heap")
    @UserMessage("{{metricsQuestion}}")
    String askMetrics(@V("metricsQuestion") String metricsQuestion);
}
