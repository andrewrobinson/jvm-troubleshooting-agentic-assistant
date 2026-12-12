package com.javaassistant;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Two tools over a catalogue of error codes: look one up by its code, or find codes by describing a problem.
 * The search is simple keyword retrieval, the smallest form of RAG: Java picks the entries, the LLM reads them.
 */
public class ErrorCodeTools {

    private static final int MAX_RESULTS = 3;
    private static final Set<String> IGNORED_WORDS = Set.of("a", "an", "the", "is", "are", "of", "to", "in", "for", "and", "or", "not", "why", "what");

    public record ErrorCode(String code, String service, String severity, String title, String cause, String fix) {

        String describe() {
            return code + " (" + severity + ", " + service + "): " + title + "\n  Cause: " + cause + "\n  Fix: " + fix;
        }

        String searchableText() {
            return String.join(" ", code, service, title, cause, fix).toLowerCase(Locale.ROOT);
        }
    }

    private final List<ErrorCode> codes;

    public ErrorCodeTools(Path jsonFile) throws IOException {
        codes = new ObjectMapper().readValue(jsonFile.toFile(), new TypeReference<List<ErrorCode>>() { });
    }

    @Tool("Returns what an error code means, its cause and how to fix it")
    public String lookupErrorCode(@P("an error code as it appears in the log, such as ORD-5031") String code) {
        String wanted = code.strip().replaceAll("^\\[|]$", "");
        return codes.stream()
            .filter(entry -> entry.code().equalsIgnoreCase(wanted))
            .findFirst()
            .map(ErrorCode::describe)
            .orElse("There is no error code \"" + code + "\". To find codes by describing the problem, use searchErrorCodes.");
    }

    @Tool("Finds the error codes whose description best matches some words, when you do not know the code")
    public String searchErrorCodes(@P("words describing the problem, such as connection pool timeout") String words) {
        Set<String> wanted = Arrays.stream(words.toLowerCase(Locale.ROOT).split("[^a-z0-9-]+"))
            .filter(word -> word.length() > 1 && !IGNORED_WORDS.contains(word))
            .collect(Collectors.toSet());
        List<ErrorCode> best = codes.stream()
            .filter(entry -> score(entry, wanted) > 0)
            .sorted(Comparator.comparingInt((ErrorCode entry) -> score(entry, wanted)).reversed())
            .limit(MAX_RESULTS)
            .toList();
        if (best.isEmpty()) {
            return "No error code matches \"" + words + "\".";
        }
        return best.stream().map(ErrorCode::describe).collect(Collectors.joining("\n"));
    }

    /** How many of the wanted words the entry mentions. */
    private static int score(ErrorCode entry, Set<String> wanted) {
        String text = entry.searchableText();
        return (int) wanted.stream().filter(text::contains).count();
    }
}
