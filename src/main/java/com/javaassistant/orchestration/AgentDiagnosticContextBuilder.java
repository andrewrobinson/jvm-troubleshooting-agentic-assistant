package com.javaassistant.orchestration;

import com.javaassistant.context.ArtifactDiagnosticContext;
import com.javaassistant.context.ContextCoverage;
import com.javaassistant.context.ContextSlice;
import com.javaassistant.context.DiagnosticContextIndexer;
import com.javaassistant.context.DiagnosticContextRenderSupport;
import com.javaassistant.context.DiagnosticHighlight;
import com.javaassistant.context.IndexedArtifactDiagnosticContext;
import com.javaassistant.diagnostics.ArtifactType;
import com.javaassistant.diagnostics.InputArtifact;
import com.javaassistant.diagnostics.ParsedArtifact;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Builds bounded starting diagnostic context inputs for agents from fully parsed artifacts and coverage metadata.
 */
public class AgentDiagnosticContextBuilder {

    private static final int MAX_COVERAGE_ITEMS_RENDERED = 12;

    public String buildSingleArtifactContext(InputArtifact artifact, IndexedArtifactDiagnosticContext indexedContext) {
        StringBuilder builder = new StringBuilder();
        builder.append("MODE: SINGLE_ARTIFACT\n");
        appendSingleArtifactSummary(builder, indexedContext);
        appendContext(builder, "ARTIFACT", artifact, indexedContext.diagnosticContext());
        return builder.toString().strip();
    }

    private void appendContext(
        StringBuilder builder,
        String title,
        InputArtifact artifact,
        ArtifactDiagnosticContext context
    ) {
        appendSectionHeader(builder, title);
        appendArtifactMetadata(builder, artifact);
        appendStructuredFacts(builder, context != null ? context.structuredFacts() : Map.of());
        appendHighlights(builder, context != null ? context.diagnosticHighlights() : List.of());
        appendSlices(builder, "STRUCTURED_CONTEXT_SLICES", context != null ? context.structuredSlices() : List.of());
        appendSlices(builder, "REPRESENTATIVE_CONTEXT_SLICES", context != null ? context.representativeSlices() : List.of());
        appendCoverage(builder, context != null ? context.coverage() : null);
    }

    private void appendSingleArtifactSummary(StringBuilder builder, IndexedArtifactDiagnosticContext indexedContext) {
        if (indexedContext == null || indexedContext.parsedArtifact() == null) {
            return;
        }

        ArtifactType artifactType = indexedContext.parsedArtifact().type();
        String sectionTitle = null;
        Map<String, Object> summary = Map.of();
        sectionTitle = "GC_STARTING_SUMMARY";
        summary = gcSingleArtifactSummary(indexedContext);

        if (sectionTitle == null || summary.isEmpty()) {
            return;
        }

        appendSectionHeader(builder, sectionTitle);
        builder.append(DiagnosticContextRenderSupport.indent(
            DiagnosticContextRenderSupport.renderFullValue(summary),
            "  "
        )).append('\n');
    }

    private void appendArtifactMetadata(StringBuilder builder, InputArtifact artifact) {
        builder.append("- Type: ").append(artifact != null ? artifact.type() : "(none)").append('\n');
        if (artifact != null && artifact.metadata() != null && artifact.metadata().sourcePath() != null) {
            builder.append("- Source: ").append(renderScalar(sourcePath(artifact))).append('\n');
        }
    }

    private void appendStructuredFacts(StringBuilder builder, Map<String, Object> structuredFacts) {
        appendSectionHeader(builder, "STRUCTURED_FACTS");
        if (structuredFacts == null || structuredFacts.isEmpty()) {
            builder.append("- none\n");
            return;
        }
        for (Map.Entry<String, Object> entry : structuredFacts.entrySet()) {
            builder.append("- ").append(entry.getKey()).append(": ").append(renderScalar(entry.getValue())).append('\n');
        }
    }

    private void appendHighlights(StringBuilder builder, List<DiagnosticHighlight> highlights) {
        appendSectionHeader(builder, "DIAGNOSTIC_HIGHLIGHTS");
        if (highlights == null || highlights.isEmpty()) {
            builder.append("- none\n");
            return;
        }
        int limit = Math.min(DiagnosticContextIndexer.MAX_STARTING_HIGHLIGHTS, highlights.size());
        for (int index = 0; index < limit; index++) {
            DiagnosticHighlight highlight = highlights.get(index);
            builder.append(index + 1).append(". ").append(renderScalar(highlight.label())).append('\n');
            if (highlight.detail() != null && !highlight.detail().isBlank()) {
                builder.append("   Detail:\n");
                builder.append(DiagnosticContextRenderSupport.indent(
                    DiagnosticContextRenderSupport.renderFullValue(highlight.detail()),
                    "     "
                )).append('\n');
            }
            if (highlight.traceability() != null && !highlight.traceability().isBlank()) {
                builder.append("   Source: ").append(renderSource(highlight.traceability())).append('\n');
            }
            if (highlight.metrics() != null && !highlight.metrics().isEmpty()) {
                builder.append("   Metrics:\n");
                builder.append(DiagnosticContextRenderSupport.indent(
                    DiagnosticContextRenderSupport.renderFullValue(highlight.metrics()),
                    "     "
                )).append('\n');
            }
        }
        if (highlights.size() > limit) {
            builder.append("- ... ").append(highlights.size() - limit).append(" more highlight(s) omitted.\n");
        }
    }

    private void appendSlices(StringBuilder builder, String title, List<ContextSlice> slices) {
        appendSectionHeader(builder, title);
        if (slices == null || slices.isEmpty()) {
            builder.append("- none\n");
            return;
        }
        int index = 1;
        for (ContextSlice slice : slices) {
            builder.append("- Slice ").append(index).append(": ").append(renderScalar(slice.label())).append('\n');
            builder.append("  ID: ").append(renderScalar(slice.sliceId())).append('\n');
            if (slice.traceability() != null && !slice.traceability().isBlank()) {
                builder.append("  Source: ").append(renderSource(slice.traceability())).append('\n');
            }
            if (slice.truncated()) {
                builder.append("  Truncated: true\n");
            }
            builder.append("  Content:\n");
            builder.append(DiagnosticContextRenderSupport.indent(slice.content() != null ? slice.content() : "(none)", "    ")).append('\n');
            index++;
        }
    }

    private void appendCoverage(StringBuilder builder, ContextCoverage coverage) {
        appendSectionHeader(builder, "CONTEXT_COVERAGE");
        if (coverage == null) {
            builder.append("- none\n");
            return;
        }
        builder.append("- Additional Context Available: ").append(coverage.additionalContextAvailable()).append('\n');
        appendCoverageItems(builder, "Omitted Structured Sections", coverage.omittedStructuredBlocks());
        appendCoverageItems(builder, "Omitted Context Slices", coverage.omittedRawSlices());
        appendCoverageItems(builder, "Parse Gaps", coverage.parseGaps());
        appendCoverageItems(builder, "Truncated Starting Items", coverage.truncationMarkers());
        if (coverage.additionalContextAvailable()) {
            builder.append("- Retrieval Hint: leave the selector blank to fetch the next omitted item. Use sliceId=<id> to reopen a specific slice, and page long slices with sliceId=<id>, offset=<charOffset>, chars=<charCount>.\n");
        }
    }

    private void appendCoverageItems(StringBuilder builder, String label, List<String> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        builder.append("- ").append(label).append(" (").append(values.size()).append("): ");
        int limit = Math.min(MAX_COVERAGE_ITEMS_RENDERED, values.size());
        builder.append(String.join(", ", values.subList(0, limit)));
        if (values.size() > limit) {
            builder.append(", ... ").append(values.size() - limit).append(" more");
        }
        builder.append('\n');
    }

    private void appendSectionHeader(StringBuilder builder, String title) {
        builder.append('\n').append(title).append(":\n");
    }

    private String sourcePath(InputArtifact artifact) {
        return artifact != null && artifact.metadata() != null ? artifact.metadata().sourcePath() : null;
    }

    private String renderScalar(Object value) {
        return DiagnosticContextRenderSupport.renderScalar(value);
    }

    private String renderSource(String value) {
        return DiagnosticContextRenderSupport.renderSourceAnchor(value);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapValue(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private Map<String, Object> gcSingleArtifactSummary(IndexedArtifactDiagnosticContext indexedContext) {
        ParsedArtifact parsedArtifact = indexedContext != null ? indexedContext.parsedArtifact() : null;
        if (parsedArtifact == null) {
            return Map.of();
        }

        Map<String, Object> summary = mapValue(parsedArtifact.extractedData().get("summary"));
        Map<String, Object> pressure = mapValue(parsedArtifact.extractedData().get("collectorPressureSummary"));
        Map<String, Object> recovery = mapValue(parsedArtifact.extractedData().get("recoverySummary"));
        Map<String, Object> failure = mapValue(parsedArtifact.extractedData().get("failureSummary"));
        Map<String, Object> g1 = mapValue(parsedArtifact.extractedData().get("g1CycleProgressionSummary"));
        Map<String, Object> concurrent = mapValue(parsedArtifact.extractedData().get("concurrentSummary"));
        Map<String, Object> pauseBreakdown = mapValue(parsedArtifact.extractedData().get("pauseBreakdown"));

        if (summary.isEmpty() && pressure.isEmpty() && recovery.isEmpty()) {
            return Map.of();
        }

        String collector = collectorName(parsedArtifact, pressure);
        String dominantPauseCause = firstNonBlank(
            stringValue(pressure.get("dominantPauseCauseByTotalPauseMs")),
            stringValue(pauseBreakdown.get("dominantPauseCauseByTotalPauseMs"))
        );
        String dominantPauseCauseByCount = stringValue(pauseBreakdown.get("dominantPauseCauseByCount"));

        List<String> summaryLines = new ArrayList<>();

        double p95PauseMs = firstPositiveDouble(pressure, "p95PauseMs", summary, "p95PauseMs");
        double maxPauseMs = firstPositiveDouble(pressure, "maxPauseMs", summary, "maxPauseMs");
        double stopTheWorldOverheadPct = doubleValue(summary, "stopTheWorldOverheadPct");
        if (hasPositiveMetric(p95PauseMs, maxPauseMs, stopTheWorldOverheadPct)) {
            summaryLines.add(String.format(
                Locale.ROOT,
                "Pause profile: p95 %s; max %s; stop-the-world overhead %s.",
                humanMs(p95PauseMs),
                humanMs(maxPauseMs),
                humanPercent(stopTheWorldOverheadPct)
            ));
        }

        String normalizedCollector = hasText(collector) ? collector.toUpperCase(Locale.ROOT) : "";
        appendSingleArtifactFullGcSynopsisLine(summaryLines, pressure, summary);

        appendSingleArtifactRecoverySynopsisLine(summaryLines, pressure, recovery);

        if (hasText(dominantPauseCause) || hasText(dominantPauseCauseByCount)) {
            summaryLines.add(String.format(
                Locale.ROOT,
                "Pause mix: dominant total-pause cause %s; dominant count cause %s.",
                humanTextOrNone(dominantPauseCause),
                humanTextOrNone(dominantPauseCauseByCount)
            ));
        }

        appendSingleArtifactCollectorSpecificSynopsisLine(
            summaryLines,
            normalizedCollector,
            pressure,
            summary,
            failure,
            g1,
            concurrent
        );

        LinkedHashMap<String, Object> synopsis = new LinkedHashMap<>();
        if (hasText(collector)) {
            synopsis.put("collector", collector);
        }
        if (!summaryLines.isEmpty()) {
            synopsis.put("summaryLines", List.copyOf(summaryLines.stream().limit(5).toList()));
        }

        Map<String, Object> dominantIncident = gcIncidentSnapshot(selectDominantGcIncidentSlice(indexedContext));
        if (!dominantIncident.isEmpty()) {
            synopsis.put("dominantIncident", dominantIncident);
        }
        return synopsis.isEmpty() ? Map.of() : Map.copyOf(synopsis);
    }

    private void appendSingleArtifactFullGcSynopsisLine(
        List<String> summaryLines,
        Map<String, Object> pressure,
        Map<String, Object> summary
    ) {
        long fullGcCount = firstPositiveLong(pressure, "fullGcCount", summary, "fullGcCount");
        double maxFullGcPauseMs = firstPositiveDouble(summary, "maxFullGcPauseMs", pressure, "maxPauseMs");
        long metaspaceTriggeredFullGcCount = firstPositiveLong(
            pressure,
            "metaspaceTriggeredFullGcCount",
            summary,
            "metaspaceTriggeredFullGcCount"
        );
        if (!hasPositiveMetric(fullGcCount, maxFullGcPauseMs, metaspaceTriggeredFullGcCount)) {
            return;
        }

        summaryLines.add(String.format(
            Locale.ROOT,
            "Full-GC profile: count %d; longest full GC %s; metaspace-triggered full GCs %d.",
            fullGcCount,
            humanMs(maxFullGcPauseMs),
            metaspaceTriggeredFullGcCount
        ));
    }

    private void appendSingleArtifactRecoverySynopsisLine(
        List<String> summaryLines,
        Map<String, Object> pressure,
        Map<String, Object> recovery
    ) {
        double peakPostGcOccupancyRatio = firstPositiveDouble(pressure, "peakPostGcOccupancyRatio", recovery, "peakPostGcOccupancyRatio");
        double averagePostGcOccupancyRatio = firstPositiveDouble(pressure, "averagePostGcOccupancyRatio", recovery, "averagePostGcOccupancyRatio");
        long nearCapacityAfterGcCount = firstPositiveLong(pressure, "nearCapacityAfterGcCount", recovery, "nearCapacityAfterGcCount");
        if (!hasPositiveMetric(peakPostGcOccupancyRatio, averagePostGcOccupancyRatio, nearCapacityAfterGcCount)) {
            return;
        }

        summaryLines.add(String.format(
            Locale.ROOT,
            "Recovery shape: peak post-GC occupancy %s; average post-GC occupancy %s; near-capacity events %d.",
            humanRatioPercent(peakPostGcOccupancyRatio),
            humanRatioPercent(averagePostGcOccupancyRatio),
            nearCapacityAfterGcCount
        ));
    }

    private void appendSingleArtifactCollectorSpecificSynopsisLine(
        List<String> summaryLines,
        String normalizedCollector,
        Map<String, Object> pressure,
        Map<String, Object> summary,
        Map<String, Object> failure,
        Map<String, Object> g1,
        Map<String, Object> concurrent
    ) {
        switch (normalizedCollector) {
            case "G1" -> {
                long toSpaceExhaustedCount = longValue(failure, "toSpaceExhaustedCount");
                long fullCompactionAttemptCount = longValue(failure, "fullCompactionAttemptCount");
                long lowReclaimHighRetentionFullGcCount = longValue(g1, "lowReclaimHighRetentionFullGcCount");
                if (hasPositiveMetric(toSpaceExhaustedCount, fullCompactionAttemptCount, lowReclaimHighRetentionFullGcCount)) {
                    summaryLines.add(String.format(
                        Locale.ROOT,
                        "G1 distress signals: to-space exhausted %d; full compaction attempts %d; low-reclaim high-retention full GCs %d.",
                        toSpaceExhaustedCount,
                        fullCompactionAttemptCount,
                        lowReclaimHighRetentionFullGcCount
                    ));
                }
            }
            case "CMS" -> {
                long concurrentModeFailureCount = longValue(failure, "concurrentModeFailureCount");
                long promotionFailedCount = longValue(failure, "promotionFailedCount");
                double longestConcurrentPhaseMs = doubleValue(concurrent, "longestConcurrentPhaseMs");
                if (hasPositiveMetric(concurrentModeFailureCount, promotionFailedCount, longestConcurrentPhaseMs)) {
                    summaryLines.add(String.format(
                        Locale.ROOT,
                        "CMS fallback signals: concurrent mode failure %d; promotion failed %d; longest concurrent phase %s.",
                        concurrentModeFailureCount,
                        promotionFailedCount,
                        humanMs(longestConcurrentPhaseMs)
                    ));
                }
            }
            case "SERIAL", "PARALLEL" -> {
                long maxFullGcStreak = longValue(pressure, "maxFullGcStreak");
                double averageReclaimedMb = firstPositiveDouble(pressure, "averageReclaimedMb", Map.of(), "");
            }
            case "ZGC" -> {
                long allocationStallCount = firstPositiveLong(pressure, "allocationStallCount", summary, "allocationStallCount");
                long maxAllocationStallStreak = longValue(pressure, "maxAllocationStallStreak");
                if (hasPositiveMetric(allocationStallCount, maxAllocationStallStreak)) {
                    summaryLines.add(String.format(
                        Locale.ROOT,
                        "ZGC stall signals: allocation stalls %d; max allocation-stall streak %d.",
                        allocationStallCount,
                        maxAllocationStallStreak
                    ));
                }
            }
            default -> {
            }
        }
    }

    private ContextSlice selectDominantGcIncidentSlice(IndexedArtifactDiagnosticContext indexedContext) {
        if (indexedContext == null || indexedContext.diagnosticContext() == null) {
            return null;
        }
        List<ContextSlice> representativeSlices = indexedContext.diagnosticContext().representativeSlices();
        if (representativeSlices == null || representativeSlices.isEmpty()) {
            return null;
        }

        for (ContextSlice slice : representativeSlices) {
            if (slice.sliceId() != null && slice.sliceId().startsWith("gc-incident-dominant-")) {
                return slice;
            }
        }
        for (ContextSlice slice : representativeSlices) {
            if (slice.sliceId() != null && slice.sliceId().startsWith("gc-incident-")) {
                return slice;
            }
        }
        return representativeSlices.getFirst();
    }

    private Map<String, Object> gcIncidentSnapshot(ContextSlice slice) {
        if (slice == null) {
            return Map.of();
        }

        LinkedHashMap<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("sliceId", slice.sliceId());
        snapshot.put("label", slice.label());
        if (slice.traceability() != null && !slice.traceability().isBlank()) {
            snapshot.put("source", renderSource(slice.traceability()));
        }
        if (slice.content() != null && !slice.content().isBlank()) {
            snapshot.put("excerpt", compactSliceExcerpt(slice.content()));
        }
        return Map.copyOf(snapshot);
    }

    private String compactSliceExcerpt(String content) {
        List<String> lines = DiagnosticContextRenderSupport.lines(content);
        String excerpt = String.join("\n", lines.stream().limit(6).toList());
        return DiagnosticContextRenderSupport.truncateBlock(excerpt, 700);
    }

    private String collectorName(ParsedArtifact parsedArtifact, Map<String, Object> pressure) {
        String collector = stringValue(pressure.get("collector"));
        if (hasText(collector)) {
            return collector;
        }
        return parsedArtifact != null ? stringValue(parsedArtifact.extractedData().get("collector")) : "";
    }

    private boolean hasPositiveMetric(Number... values) {
        if (values == null) {
            return false;
        }
        for (Number value : values) {
            if (value != null && value.doubleValue() > 0.0d) {
                return true;
            }
        }
        return false;
    }

    private String humanMs(double value) {
        return value > 0.0d ? round(value) + " ms" : "none";
    }

    private String humanPercent(double value) {
        return value > 0.0d ? round(value) + "%" : "none";
    }

    private String humanRatioPercent(double value) {
        return value > 0.0d ? round(value * 100.0d) + "%" : "none";
    }

    private String humanTextOrNone(String value) {
        return hasText(value) ? value : "none";
    }

    private long firstPositiveLong(Map<String, Object> firstSource, String firstKey, Map<String, Object> secondSource, String secondKey) {
        long value = longValue(firstSource, firstKey);
        if (value > 0L) {
            return value;
        }
        return longValue(secondSource, secondKey);
    }

    private double firstPositiveDouble(Map<String, Object> firstSource, String firstKey, Map<String, Object> secondSource, String secondKey) {
        double value = doubleValue(firstSource, firstKey);
        if (value > 0.0d) {
            return value;
        }
        return doubleValue(secondSource, secondKey);
    }

    private long longValue(Map<String, Object> source, String key) {
        Object value = source.get(key);
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private double doubleValue(Map<String, Object> source, String key) {
        Object value = source.get(key);
        return value instanceof Number number ? number.doubleValue() : 0.0d;
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value).strip();
    }

    private String firstNonBlank(String first, String second) {
        return hasText(first) ? first : hasText(second) ? second : "";
    }

    private double round(double value) {
        return Math.round(value * 1000.0d) / 1000.0d;
    }
}
