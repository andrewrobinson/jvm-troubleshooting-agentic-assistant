package com.javaassistant;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Dashboard tiles pasted into text files, one file per tile, in one folder per report. Java reads them, keeps what is
 * inside the report window, and works out the facts an LLM should not have to: what each file covers, where data is
 * missing, and when each error code was first and last seen.
 *
 * <p>The format is a guess until real pastes are seen, so all of it is in this class:
 * <ul>
 *   <li>A table, tab-separated (copied from a tile) or comma-separated with quotes (downloaded), with a header row.
 *   The time column is the one named timestamp, time, date or start, otherwise the first.</li>
 *   <li>If every other column holds numbers, the tile is metrics: each column is one metric, named by its header,
 *   or by the file name when there is only one.</li>
 *   <li>Otherwise it is logs: each row becomes one log line, its cells joined by spaces.</li>
 *   <li>A file without a header row, whose lines start with a time, is raw log text. A line without a time, such as a
 *   stack trace line, belongs to the line before it.</li>
 * </ul>
 * Times may be ISO, with a space or a T, with or without seconds, fraction and offset, or epoch milliseconds.
 * A time without an offset is in the report's time zone.
 */
public final class PastedInput {

    private static final Pattern TIME = Pattern.compile(
        "(\\d{4}-\\d{2}-\\d{2})[ T](\\d{2}:\\d{2}(?::\\d{2}(?:\\.\\d+)?)?)\\s*(Z|[+-]\\d{2}:?\\d{2})?");
    private static final Pattern LEADING_TIME = Pattern.compile("^" + TIME.pattern() + "\\s*(.*)$");
    private static final Pattern EPOCH_MILLIS = Pattern.compile("\\d{13}");
    private static final Pattern ERROR_CODE = Pattern.compile("\\b([A-Z]{2,}-\\d{4})\\b");
    private static final List<String> TIME_HEADERS = List.of("timestamp", "time", "date", "start", "start time");
    private static final DateTimeFormatter LINE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter POINT_TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    record LogRow(ZonedDateTime time, String text) {
    }

    record Point(ZonedDateTime time, String value) {
    }

    private final ReportWindow window;
    private final List<LogRow> logRows = new ArrayList<>();
    private final Map<String, List<Point>> metrics = new LinkedHashMap<>();
    private final List<String> files = new ArrayList<>();
    private final List<String> gaps = new ArrayList<>();

    private PastedInput(ReportWindow window) {
        this.window = window;
    }

    /** Reads every file in the folder, in name order. Hidden files are skipped. */
    static PastedInput read(Path folder, ReportWindow window) throws IOException {
        PastedInput input = new PastedInput(window);
        List<Path> tiles;
        try (Stream<Path> listing = Files.list(folder)) {
            tiles = listing.filter(Files::isRegularFile)
                .filter(file -> !file.getFileName().toString().startsWith("."))
                .sorted().toList();
        }
        if (tiles.isEmpty()) {
            throw new IOException("No pasted files in " + folder);
        }
        for (Path tile : tiles) {
            input.readTile(tile);
        }
        input.logRows.sort(Comparator.comparing(LogRow::time));
        return input;
    }

    /** The log rows inside the window, oldest first, each as "yyyy-MM-dd HH:mm:ss text". */
    List<String> logLines() {
        return logRows.stream().map(row -> LINE_TIME.format(row.time()) + " " + row.text()).toList();
    }

    /** Each metric's values inside the window, as "MM-dd HH:mm=value". */
    Map<String, List<String>> metricSeries() {
        Map<String, List<String>> series = new LinkedHashMap<>();
        metrics.forEach((name, points) -> series.put(name,
            points.stream().map(point -> POINT_TIME.format(point.time()) + "=" + point.value()).toList()));
        return series;
    }

    /** What was pasted, where data is missing, and each error code's first and last time, for the LLMs. */
    String asFacts() {
        StringBuilder facts = new StringBuilder("What was pasted, worked out by Java:\n");
        files.forEach(file -> facts.append("- ").append(file).append("\n"));
        if (!gaps.isEmpty()) {
            facts.append("Missing data, so say these parts were not checked:\n");
            gaps.forEach(gap -> facts.append("- ").append(gap).append("\n"));
        }
        Map<String, List<ZonedDateTime>> seen = new TreeMap<>();
        for (LogRow row : logRows) {
            Matcher matcher = ERROR_CODE.matcher(row.text());
            while (matcher.find()) {
                seen.computeIfAbsent(matcher.group(1), code -> new ArrayList<>()).add(row.time());
            }
        }
        if (seen.isEmpty()) {
            return facts.append("No error codes in the pasted logs.\n").toString();
        }
        facts.append("Error codes in the pasted logs, worked out by Java:\n");
        seen.entrySet().stream()
            .sorted(Comparator.comparing((Map.Entry<String, List<ZonedDateTime>> entry) -> entry.getValue().getLast()).reversed())
            .forEach(entry -> {
                List<ZonedDateTime> times = entry.getValue();
                facts.append("- ").append(entry.getKey()).append(": ").append(times.size())
                    .append(times.size() == 1 ? " time" : " times")
                    .append(", first ").append(ReportWindow.SHOWN.format(times.getFirst()))
                    .append(", last ").append(ReportWindow.SHOWN.format(times.getLast()))
                    .append(times.stream().anyMatch(window::overnight) ? ", overnight" : ", before the overnight part")
                    .append(", last seen ").append(window.before(times.getLast())).append(" before now\n");
            });
        return facts.toString();
    }

    private void readTile(Path file) throws IOException {
        String name = file.getFileName().toString();
        List<String> lines = Files.readAllLines(file).stream().filter(line -> !line.isBlank()).toList();
        if (lines.isEmpty()) {
            files.add(name + ": empty");
            return;
        }
        if (LEADING_TIME.matcher(lines.getFirst()).matches()) {
            readRawLog(name, lines);
            return;
        }
        char delimiter = lines.getFirst().indexOf('\t') >= 0 ? '\t' : lines.getFirst().indexOf(';') >= 0 && lines.getFirst().indexOf(',') < 0 ? ';' : ',';
        List<String> header = cells(lines.getFirst(), delimiter);
        List<List<String>> rows = lines.subList(1, lines.size()).stream().map(line -> cells(line, delimiter)).toList();
        int timeColumn = 0;
        for (int i = 0; i < header.size(); i++) {
            if (TIME_HEADERS.contains(header.get(i).strip().toLowerCase(Locale.ROOT))) {
                timeColumn = i;
                break;
            }
        }
        List<Integer> others = new ArrayList<>();
        for (int i = 0; i < header.size(); i++) {
            if (i != timeColumn) {
                others.add(i);
            }
        }
        boolean numbers = !others.isEmpty() && !rows.isEmpty() && others.stream().allMatch(column -> rows.stream()
            .map(row -> column < row.size() ? row.get(column).strip() : "")
            .allMatch(cell -> cell.isEmpty() || isNumber(cell)));
        int outside = 0;
        int untimed = 0;
        List<ZonedDateTime> kept = new ArrayList<>();
        for (List<String> row : rows) {
            ZonedDateTime time = timeColumn < row.size() ? parseTime(row.get(timeColumn), window.now().getZone()) : null;
            if (time == null) {
                untimed++;
                continue;
            }
            if (!window.contains(time)) {
                outside++;
                continue;
            }
            kept.add(time);
            if (numbers) {
                for (int column : others) {
                    String value = column < row.size() ? row.get(column).strip() : "";
                    String metric = others.size() == 1 ? baseName(name) : header.get(column).strip();
                    if (!value.isEmpty()) {
                        metrics.computeIfAbsent(metric, key -> new ArrayList<>()).add(new Point(time, value));
                    }
                }
            } else {
                List<String> text = new ArrayList<>();
                for (int column : others) {
                    if (column < row.size() && !row.get(column).isBlank()) {
                        text.add(row.get(column).strip());
                    }
                }
                logRows.add(new LogRow(time, String.join(" ", text)));
            }
        }
        metrics.values().forEach(points -> points.sort(Comparator.comparing(Point::time)));
        String count = !numbers ? kept.size() + " log rows"
            : kept.size() + " times of " + (others.size() == 1 ? "the metric " + baseName(name)
                : "the metrics " + String.join(", ", others.stream().map(header::get).map(String::strip).toList()));
        describe(name, count, kept, outside, untimed, numbers);
    }

    private void readRawLog(String name, List<String> lines) {
        int outside = 0;
        List<ZonedDateTime> kept = new ArrayList<>();
        LogRow last = null;
        boolean lastKept = false;
        for (String line : lines) {
            Matcher matcher = LEADING_TIME.matcher(line);
            ZonedDateTime time = matcher.matches() ? parseTime(line, window.now().getZone()) : null;
            if (time == null) {
                if (last != null && lastKept) {
                    logRows.set(logRows.size() - 1, last = new LogRow(last.time(), last.text() + "\n" + line));
                }
                continue;
            }
            lastKept = window.contains(time);
            if (!lastKept) {
                outside++;
                continue;
            }
            kept.add(time);
            last = new LogRow(time, matcher.group(4));
            logRows.add(last);
        }
        describe(name, kept.size() + " log lines", kept, outside, 0, false);
    }

    /** One line about the file, and gaps: metrics should cover the whole window; logs may be quiet. */
    private void describe(String name, String count, List<ZonedDateTime> kept, int outside, int untimed, boolean metric) {
        StringBuilder line = new StringBuilder(name).append(": ").append(count);
        if (!kept.isEmpty()) {
            List<ZonedDateTime> sorted = kept.stream().sorted().distinct().toList();
            line.append(", ").append(ReportWindow.SHOWN.format(sorted.getFirst()))
                .append(" to ").append(ReportWindow.SHOWN.format(sorted.getLast()));
            if (metric) {
                findGaps(name, sorted);
            }
        } else {
            gaps.add(name + " has nothing inside the report window");
        }
        if (outside > 0) {
            line.append("; ").append(outside).append(" outside the window, left out");
        }
        if (untimed > 0) {
            line.append("; ").append(untimed).append(" rows without a readable time, left out");
        }
        files.add(line.toString());
    }

    private void findGaps(String name, List<ZonedDateTime> times) {
        Duration step = times.size() > 1 ? Duration.between(times.get(0), times.get(1)) : Duration.ofHours(1);
        for (int i = 2; i < times.size(); i++) {
            Duration next = Duration.between(times.get(i - 1), times.get(i));
            step = next.compareTo(step) < 0 ? next : step;
        }
        Duration allowed = step.multipliedBy(2);
        if (Duration.between(window.from(), times.getFirst()).compareTo(allowed) > 0) {
            gaps.add(name + " starts at " + ReportWindow.SHOWN.format(times.getFirst()) + ", after the window starts");
        }
        for (int i = 1; i < times.size(); i++) {
            if (Duration.between(times.get(i - 1), times.get(i)).compareTo(allowed) > 0) {
                gaps.add(name + " has nothing from " + ReportWindow.SHOWN.format(times.get(i - 1))
                    + " to " + ReportWindow.SHOWN.format(times.get(i)));
            }
        }
        if (Duration.between(times.getLast(), window.now()).compareTo(allowed) > 0) {
            gaps.add(name + " ends at " + ReportWindow.SHOWN.format(times.getLast()) + ", " + window.before(times.getLast())
                + " before now");
        }
    }

    /** A time as pasted, or null when it is not one. */
    static ZonedDateTime parseTime(String text, ZoneId zone) {
        String cell = text.strip();
        if (EPOCH_MILLIS.matcher(cell).matches()) {
            return Instant.ofEpochMilli(Long.parseLong(cell)).atZone(zone);
        }
        Matcher matcher = TIME.matcher(cell);
        if (!matcher.lookingAt()) {
            return null;
        }
        String local = matcher.group(1) + "T" + matcher.group(2) + (matcher.group(2).length() == 5 ? ":00" : "");
        if (matcher.group(3) == null) {
            return LocalDateTime.parse(local).atZone(zone);
        }
        String offset = matcher.group(3).equals("Z") ? "Z"
            : matcher.group(3).contains(":") ? matcher.group(3) : matcher.group(3).substring(0, 3) + ":" + matcher.group(3).substring(3);
        return OffsetDateTime.parse(local + offset).atZoneSameInstant(zone);
    }

    /** Splits one row, keeping a quoted cell whole and turning "" inside quotes into ". */
    static List<String> cells(String line, char delimiter) {
        List<String> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else if (c == '"') {
                    quoted = false;
                } else {
                    cell.append(c);
                }
            } else if (c == '"' && cell.isEmpty()) {
                quoted = true;
            } else if (c == delimiter) {
                cells.add(cell.toString());
                cell.setLength(0);
            } else {
                cell.append(c);
            }
        }
        cells.add(cell.toString());
        return cells;
    }

    private static boolean isNumber(String cell) {
        try {
            Double.parseDouble(cell.replace(",", ""));
            return true;
        } catch (NumberFormatException notANumber) {
            return false;
        }
    }

    private static String baseName(String file) {
        int dot = file.lastIndexOf('.');
        return dot > 0 ? file.substring(0, dot) : file;
    }
}
