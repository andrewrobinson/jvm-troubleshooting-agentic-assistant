package com.javaassistant.report;

import com.javaassistant.diagnostics.AnalysisReport;
import com.javaassistant.diagnostics.Evidence;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Full-fidelity user-facing renderer for local CLI use.
 */
public class UserConsoleReportRenderer {

    private static final String SECTION_SUMMARY = "Summary";
    private static final String SECTION_KEY_METRICS = "Key metrics";
    private static final String SECTION_LIKELY_ISSUES = "Likely issues";
    private static final String SECTION_RECOMMENDED_ACTIONS = "Recommended actions";
    private static final String LEGACY_SECTION_NEXT_STEPS = "Next steps";
    private static final Pattern MARKDOWN_HEADING_PREFIX = Pattern.compile("^#{1,6}\\s*");
    private static final Pattern LIST_PREFIX = Pattern.compile("^[-*+]\\s+");
    private static final Pattern EMPHASIZED_HEADING = Pattern.compile("^(\\*\\*|__|\\*|_)(.+?:)\\1\\s*(.*)$");

    public String render(AnalysisReport report) {
        if (report == null || !report.hasAiAgentBackedUserNarrative()) {
            return "AI agent-backed troubleshooting analysis is unavailable for this report.";
        }

        Map<String, String> narrativeSections = parseNarrativeSections(report.userNarrative());
        StringBuilder builder = new StringBuilder();

        appendAssessment(builder, report, narrativeSections);
        appendKeyMetrics(builder, narrativeSections);
        appendIssues(builder, narrativeSections);
        appendRecommendedActions(builder, narrativeSections);
        appendMissingData(builder, report);

        return builder.toString().trim();
    }

    private void appendAssessment(StringBuilder builder, AnalysisReport report, Map<String, String> narrativeSections) {
        builder.append("\nTroubleshooting Assessment:\n");
        String summary = narrativeSections.get(SECTION_SUMMARY);
        String assessment = hasMeaningfulContent(summary) ? summary.strip() : report.userNarrative().strip();
        builder.append(assessment).append('\n');
    }

    private void appendKeyMetrics(StringBuilder builder, Map<String, String> narrativeSections) {
        String aiMetrics = narrativeSections.get(SECTION_KEY_METRICS);
        builder.append("\nKey Metrics:\n");
        appendNarrativeSection(builder, aiMetrics);
    }

    private void appendIssues(StringBuilder builder, Map<String, String> narrativeSections) {
        String likelyIssues = narrativeSections.get(SECTION_LIKELY_ISSUES);
        if (!hasMeaningfulContent(likelyIssues)) {
            return;
        }

        builder.append("\nIssues Identified:\n");
        appendNarrativeSection(builder, likelyIssues);
    }

    private void appendRecommendedActions(StringBuilder builder, Map<String, String> narrativeSections) {
        String actions = narrativeSections.get(SECTION_RECOMMENDED_ACTIONS);
        if (!hasMeaningfulContent(actions)) {
            return;
        }

        builder.append("\nRecommended Actions:\n");
        appendNarrativeSection(builder, actions);
    }

    private void appendMissingData(StringBuilder builder, AnalysisReport report) {
        if (report.missingData().isEmpty()) {
            return;
        }

        builder.append("\nAdditional Data That Would Help:\n");
        for (String item : report.missingData()) {
            builder.append("- ").append(item).append('\n');
        }
    }

    private Map<String, String> parseNarrativeSections(String narrative) {
        LinkedHashMap<String, StringBuilder> buffers = new LinkedHashMap<>();
        String currentSection = null;

        for (String rawLine : narrative.lines().toList()) {
            String line = rawLine.stripTrailing();
            SectionMatch sectionMatch = matchSection(line);
            if (sectionMatch != null) {
                currentSection = sectionMatch.section();
                buffers.computeIfAbsent(currentSection, ignored -> new StringBuilder());
                if (!sectionMatch.remainder().isBlank()) {
                    buffers.get(currentSection).append(sectionMatch.remainder()).append('\n');
                }
                continue;
            }

            if (isIgnoredLegacySection(line)) {
                currentSection = null;
                continue;
            }

            if (currentSection == null) {
                continue;
            }
            buffers.get(currentSection).append(line).append('\n');
        }

        LinkedHashMap<String, String> sections = new LinkedHashMap<>();
        for (Map.Entry<String, StringBuilder> entry : buffers.entrySet()) {
            sections.put(entry.getKey(), entry.getValue().toString().strip());
        }
        return sections;
    }

    private SectionMatch matchSection(String line) {
        String normalized = normalizeSectionLine(line);
        for (String section : List.of(
            SECTION_SUMMARY,
            SECTION_KEY_METRICS,
            SECTION_LIKELY_ISSUES,
            SECTION_RECOMMENDED_ACTIONS
        )) {
            String heading = section + ":";
            if (normalized.regionMatches(true, 0, heading, 0, heading.length())) {
                return new SectionMatch(section, normalized.substring(heading.length()).trim());
            }
        }
        return null;
    }

    private boolean isIgnoredLegacySection(String line) {
        String normalized = normalizeSectionLine(line);
        String heading = LEGACY_SECTION_NEXT_STEPS + ":";
        return normalized.regionMatches(true, 0, heading, 0, heading.length());
    }

    private String normalizeSectionLine(String line) {
        if (line == null) {
            return "";
        }

        String normalized = line.strip();
        normalized = MARKDOWN_HEADING_PREFIX.matcher(normalized).replaceFirst("");
        normalized = LIST_PREFIX.matcher(normalized).replaceFirst("");

        Matcher emphasizedHeadingMatcher = EMPHASIZED_HEADING.matcher(normalized);
        if (emphasizedHeadingMatcher.matches()) {
            String heading = emphasizedHeadingMatcher.group(2).trim();
            String remainder = emphasizedHeadingMatcher.group(3).trim();
            return remainder.isEmpty() ? heading : heading + " " + remainder;
        }

        return normalized;
    }

    private void appendNarrativeSection(StringBuilder builder, String content) {
        for (String line : content.lines().toList()) {
            String trimmed = line.strip();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (startsWithListMarker(trimmed)) {
                builder.append(trimmed).append('\n');
            } else {
                builder.append("- ").append(trimmed).append('\n');
            }
        }
    }

    private boolean startsWithListMarker(String value) {
        if (value.startsWith("- ") || value.startsWith("* ")) {
            return true;
        }
        int dotIndex = value.indexOf('.');
        if (dotIndex <= 0 || dotIndex >= 3) {
            return false;
        }
        for (int index = 0; index < dotIndex; index++) {
            if (!Character.isDigit(value.charAt(index))) {
                return false;
            }
        }
        return value.length() > dotIndex + 1 && Character.isWhitespace(value.charAt(dotIndex + 1));
    }

    private boolean hasMeaningfulContent(String value) {
        return value != null && !value.isBlank();
    }

    private record SectionMatch(String section, String remainder) { }
}
