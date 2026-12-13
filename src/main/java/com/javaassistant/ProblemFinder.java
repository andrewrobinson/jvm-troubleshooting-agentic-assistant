package com.javaassistant;

import dev.langchain4j.agent.tool.Tool;
import java.util.List;

/**
 * One coarse tool that runs a fixed check in Java: the warnings and errors in the log, what their error codes mean,
 * and the metrics that matter. The LLM only decides whether to call it and explains what it returns.
 */
public class ProblemFinder {

    private static final List<String> METRICS =
        List.of("request_latency_ms", "error_rate_percent", "db_connections_in_use", "db_connections_max");

    private final LogTools explainingLog;
    private final MetricsTools metrics;

    /** @param explainingLog log tools built with the catalogue, so their results explain each error code */
    public ProblemFinder(LogTools explainingLog, MetricsTools metrics) {
        this.explainingLog = explainingLog;
        this.metrics = metrics;
    }

    @Tool("""
        Checks orders-service for problems in one step: returns the warnings and errors in the log, what their
        error codes mean, and the latency, error rate and database connection metrics. Use it for questions about
        why the service fails or is slow.""")
    public String findProblems() {
        StringBuilder result = new StringBuilder("Warnings and errors in the log:\n")
            .append(explainingLog.searchLogs("WARN|ERROR"))
            .append("\n\nMetrics:");
        for (String name : METRICS) {
            result.append("\n").append(metrics.getMetric(name));
        }
        return result.toString();
    }
}
