package com.javaassistant;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** The log agent's log tool. */
public class LogTools {

    private static final int MAX_LINES = 20;
    /** Error codes look like [ORD-5031]. */
    static final Pattern ERROR_CODE = Pattern.compile("\\[([A-Z]+-\\d{4})]");

    private final List<String> lines;
    private final ErrorCodeTools catalogue;

    public LogTools(Path logFile) throws IOException {
        this(logFile, null);
    }

    /** With a catalogue, searchLogs also says what each error code it finds means. */
    public LogTools(Path logFile, ErrorCodeTools catalogue) throws IOException {
        this(Files.readAllLines(logFile), catalogue);
    }

    /** Over log lines read elsewhere, such as pasted dashboard tiles. The catalogue may be null. */
    public LogTools(List<String> lines, ErrorCodeTools catalogue) {
        this.lines = List.copyOf(lines);
        this.catalogue = catalogue;
    }

    @Tool("""
        Searches the application log, the only tool that shows what actually happened. Returns the newest lines that match
        a regular expression, ignoring case, and lists the error codes in them.""")
    public String searchLogs(
        @P("a word or a Java regular expression, such as ERROR, WARN|ERROR or timed out after \\d+ms") String pattern
    ) {
        Pattern wanted = compile(pattern.strip());
        List<String> found = lines.stream().filter(line -> wanted.matcher(line).find()).toList();
        if (found.isEmpty()) {
            return "No log line matches \"" + pattern + "\". Try a single word, such as ERROR or WARN.";
        }
        // The log is oldest first. When there are too many lines, keep the newest: they say what is happening now.
        StringBuilder result = new StringBuilder();
        if (found.size() > MAX_LINES) {
            result.append("(").append(found.size() - MAX_LINES).append(" earlier lines not shown)\n");
        }
        result.append(String.join("\n", found.subList(Math.max(0, found.size() - MAX_LINES), found.size())));
        TreeSet<String> codes = new TreeSet<>();
        for (String line : found) {
            Matcher matcher = ERROR_CODE.matcher(line);
            while (matcher.find()) {
                codes.add(matcher.group(1));
            }
        }
        if (!codes.isEmpty()) {
            result.append("\nError codes in these lines: ").append(String.join(", ", codes));
            if (catalogue != null) {
                result.append("\nWhat they mean, from the catalogue:");
                for (String code : codes) {
                    String meaning = catalogue.describe(code);
                    result.append("\n").append(meaning == null ? code + ": not in the catalogue" : meaning);
                }
            }
        }
        return result.toString();
    }

    /** The pattern as a regular expression, or as plain text when it is not a valid one. */
    private static Pattern compile(String pattern) {
        try {
            return Pattern.compile(pattern, Pattern.CASE_INSENSITIVE);
        } catch (PatternSyntaxException notARegex) {
            return Pattern.compile(Pattern.quote(pattern), Pattern.CASE_INSENSITIVE);
        }
    }
}
