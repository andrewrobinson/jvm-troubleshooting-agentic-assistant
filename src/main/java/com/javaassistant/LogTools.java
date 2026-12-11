package com.javaassistant;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/** The log agent's one tool. */
public class LogTools {

    private static final int MAX_LINES = 20;

    private final List<String> lines;

    public LogTools(Path logFile) throws IOException {
        lines = Files.readAllLines(logFile);
    }

    @Tool("Returns the log lines that contain the given text, ignoring case")
    public String searchLogs(@P("one word or phrase to look for, such as ERROR, WARN or timeout") String text) {
        String wanted = text.strip().toLowerCase(Locale.ROOT);
        List<String> found = lines.stream().filter(line -> line.toLowerCase(Locale.ROOT).contains(wanted)).toList();
        if (found.isEmpty()) {
            return "No log line contains \"" + text + "\". Try a single word, such as ERROR or WARN.";
        }
        String shown = String.join("\n", found.subList(0, Math.min(MAX_LINES, found.size())));
        return found.size() > MAX_LINES ? shown + "\n(" + (found.size() - MAX_LINES) + " more lines)" : shown;
    }
}
