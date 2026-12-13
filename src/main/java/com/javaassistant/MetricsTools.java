package com.javaassistant;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The metrics agent's one tool. */
public class MetricsTools {

    /** Each metric's values, as "time=value". */
    private final Map<String, List<String>> series = new LinkedHashMap<>();

    /** Reads a CSV file: a header row with times, then one row per metric. */
    public MetricsTools(Path csvFile) throws IOException {
        var lines = Files.readAllLines(csvFile);
        String[] times = lines.getFirst().split(",");
        for (String line : lines.subList(1, lines.size())) {
            String[] cells = line.split(",");
            List<String> values = new ArrayList<>();
            for (int i = 1; i < cells.length; i++) {
                values.add(times[i] + "=" + cells[i]);
            }
            series.put(cells[0], values);
        }
    }

    /** Over metrics read elsewhere, such as pasted dashboard tiles: each metric's values as "time=value". */
    public MetricsTools(Map<String, List<String>> series) {
        this.series.putAll(series);
    }

    @Tool("Returns the values of one dashboard metric over time")
    public String getMetric(
        @P("one of: request_latency_ms, error_rate_percent, db_connections_in_use, db_connections_max, cpu_percent, heap_used_percent")
        String name
    ) {
        List<String> values = series.get(name.strip());
        if (values == null) {
            return "There is no metric \"" + name + "\". Available: " + String.join(", ", series.keySet());
        }
        return name.strip() + ": " + String.join(" ", values);
    }
}
