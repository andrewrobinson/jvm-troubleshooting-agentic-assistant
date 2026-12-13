package com.javaassistant;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Two tools over a catalogue of error codes.
 * <ul>
 *   <li>lookupErrorCode: the code is known, so a regex finds it and the match is exact.</li>
 *   <li>searchErrorCodes: only a description is known, so this is retrieval (RAG). Java embeds each entry and the
 *   description as vectors, and returns the entries whose meaning is closest. The LLM reads them.</li>
 * </ul>
 */
public class ErrorCodeTools {

    private static final int MAX_RESULTS = 3;
    /** A code such as ORD-5031, also inside [ORD-5031] or "what is ord-5031?". */
    private static final Pattern CODE = Pattern.compile("\\b([A-Z]+-\\d{4})\\b", Pattern.CASE_INSENSITIVE);

    public record ErrorCode(String code, String service, String severity, String title, String cause, String fix) {

        String describe() {
            return code + " (" + severity + ", " + service + "): " + title + "\n  Cause: " + cause + "\n  Fix: " + fix;
        }

        /** The text that gets embedded: what goes wrong. The prefix is what nomic-embed-text expects for stored text. */
        String meaning() {
            return "search_document: " + title + ". " + cause;
        }
    }

    private final Map<String, ErrorCode> codes = new LinkedHashMap<>();
    private final EmbeddingModel embeddingModel;
    private final double minScore;
    private InMemoryEmbeddingStore<TextSegment> store;

    /**
     * @param minScore how close a match must be, from 0 to 1, where 1 is the same meaning. The in-memory store turns
     *                 cosine similarity c into (c + 1) / 2, so unrelated text scores well above 0: with nomic-embed-text,
     *                 "zebra" scored about 0.72 against every entry, and right answers 0.81 to 0.86.
     */
    public ErrorCodeTools(Path jsonFile, EmbeddingModel embeddingModel, double minScore) throws IOException {
        for (ErrorCode entry : new ObjectMapper().readValue(jsonFile.toFile(), new TypeReference<List<ErrorCode>>() { })) {
            codes.put(entry.code().toUpperCase(Locale.ROOT), entry);
        }
        this.embeddingModel = embeddingModel;
        this.minScore = minScore;
    }

    private static final String LOOKUP = """
        Looks up one error code in the catalogue and returns what it means, its cause and how to fix it.
        Use it for codes you saw in the log. It does not search the log.""";
    private static final String LOOKUP_CODE = "an error code as it appears in the log, such as ORD-5031";

    @Tool(LOOKUP)
    public String lookupErrorCode(@P(LOOKUP_CODE) String code) {
        Matcher matcher = CODE.matcher(code);
        ErrorCode entry = matcher.find() ? codes.get(matcher.group(1).toUpperCase(Locale.ROOT)) : null;
        if (entry == null) {
            return "There is no error code \"" + code + "\". To find codes by describing the problem, use searchErrorCodes.";
        }
        return entry.describe();
    }

    /** What a code means, its cause and fix, or null when the catalogue does not have it. */
    String describe(String code) {
        ErrorCode entry = codes.get(code.toUpperCase(Locale.ROOT));
        return entry == null ? null : entry.describe();
    }

    /** Only lookupErrorCode, for a log agent that may not search the catalogue by description. */
    public LookupOnly lookupOnly() {
        return new LookupOnly(this);
    }

    public static final class LookupOnly {
        private final ErrorCodeTools catalogue;

        private LookupOnly(ErrorCodeTools catalogue) {
            this.catalogue = catalogue;
        }

        @Tool(LOOKUP)
        public String lookupErrorCode(@P(LOOKUP_CODE) String code) {
            return catalogue.lookupErrorCode(code).replace(" To find codes by describing the problem, use searchErrorCodes.", "");
        }
    }

    @Tool("""
        Searches the catalogue of every error code there is, not the log, for the codes closest in meaning to a
        description of a problem. It does not tell you which codes happened: only searchLogs shows that.""")
    public String searchErrorCodes(
        @P("a description of the problem, such as requests time out waiting for the database") String description
    ) {
        List<EmbeddingMatch<TextSegment>> matches;
        try {
            matches = store().search(EmbeddingSearchRequest.builder()
                // "search_query: " is the prefix nomic-embed-text expects for a question.
                .queryEmbedding(embeddingModel.embed("search_query: " + description).content())
                .maxResults(MAX_RESULTS)
                .minScore(minScore)
                .build()).matches();
        } catch (RuntimeException unavailable) {
            return "Searching by description is not available: " + unavailable.getMessage()
                + ". If you know the code, use lookupErrorCode.";
        }
        if (matches.isEmpty()) {
            return "No error code is close to \"" + description + "\".";
        }
        String heading = "Catalogue entries closest to \"" + description + "\". "
            + "These may never have happened; only the log shows that.\n";
        return heading + matches.stream()
            .map(match -> codes.get(match.embeddingId()).describe()
                + String.format(Locale.ROOT, "\n  Closeness: %.2f", match.score()))
            .collect(Collectors.joining("\n"));
    }

    /** Embeds the catalogue on the first search, so the bot still starts when the embedding model is missing. */
    private synchronized InMemoryEmbeddingStore<TextSegment> store() {
        if (store == null) {
            List<TextSegment> meanings = codes.values().stream().map(entry -> TextSegment.from(entry.meaning())).toList();
            var embeddings = embeddingModel.embedAll(meanings).content();
            InMemoryEmbeddingStore<TextSegment> filled = new InMemoryEmbeddingStore<>();
            filled.addAll(List.copyOf(codes.keySet()), embeddings, meanings);
            store = filled;
        }
        return store;
    }
}
