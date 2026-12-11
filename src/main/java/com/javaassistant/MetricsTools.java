package com.javaassistant;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** The metrics agent's one tool. Reads a CSV file: a header row with times, then one row per metric. */
public class MetricsTools {

    private final String[] times;
    private final Map<String, String[]> rows = new LinkedHashMap<>();

    public MetricsTools(Path csvFile) throws IOException {
        var lines = Files.readAllLines(csvFile);
        times = lines.getFirst().split(",");
        for (String line : lines.subList(1, lines.size())) {
            String[] cells = line.split(",");
            rows.put(cells[0], cells);
        }
    }

    @Tool("Returns the values of one dashboard metric over time")
    public String getMetric(
        @P("one of: request_latency_ms, error_rate_percent, db_connections_in_use, db_connections_max, cpu_percent, heap_used_percent")
        String name
    ) {
        String[] cells = rows.get(name.strip());
        if (cells == null) {
            return "There is no metric \"" + name + "\". Available: " + String.join(", ", rows.keySet());
        }
        StringBuilder result = new StringBuilder(cells[0]).append(":");
        for (int i = 1; i < cells.length; i++) {
            result.append(" ").append(times[i]).append("=").append(cells[i]);
        }
        return result.toString();
    }
}
