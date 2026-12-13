package com.javaassistant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PastedInputTest {

    private static final ZoneId LONDON = ZoneId.of("Europe/London");
    private static final ReportWindow FRIDAY_MORNING =
        ReportWindow.ending(LocalDateTime.parse("2026-12-11T07:00").atZone(LONDON), Duration.ofHours(24), LocalTime.of(17, 0));

    /** The sample: a 2pm problem on Thursday, then slow queries, payment timeouts and a database outage overnight. */
    @Test
    void theSampleGivesTheLogsTheMetricsAndTheFacts() throws Exception {
        PastedInput input = PastedInput.read(Path.of("samples/pasted/2026-12-11"), FRIDAY_MORNING);

        assertEquals("2026-12-10 07:00:41 INFO GET /orders 200 46ms", input.logLines().getFirst());
        assertEquals("2026-12-11 06:52:48 ERROR [ORD-5040] POST /orders 504 payment service did not answer within 10000ms",
            input.logLines().getLast());
        List<String> payment = input.metricSeries().get("payment_latency_ms");
        assertEquals("12-10 07:00=300", payment.getFirst());
        assertEquals("12-11 07:00=9000", payment.getLast());

        String facts = input.asFacts();
        assertTrue(facts.contains("; 1 outside the window, left out"), facts);
        assertTrue(facts.contains("- metrics.csv has nothing from Fri 2026-12-11 03:30 to Fri 2026-12-11 06:00"), facts);
        assertTrue(facts.contains("- ORD-5040: "), facts);
        assertTrue(facts.contains("last Fri 2026-12-11 06:52, overnight, last seen 0 h 7 min before now"), facts);
        assertTrue(facts.contains("- ORD-3002: 1 time, first Thu 2026-12-10 14:05, last Thu 2026-12-10 14:05, "
            + "before the overnight part, last seen 16 h 54 min before now"), facts);
        assertTrue(facts.indexOf("ORD-5040") < facts.indexOf("DB-1001"), "the most recent codes come first: " + facts);
    }

    @Test
    void readsCsvDownloadsRawLogTextAndSingleMetricFiles(@TempDir Path folder) throws Exception {
        Files.writeString(folder.resolve("errors.csv"), """
            Time,Content
            2026-12-11 01:00:05,"[ORD-5040] payment ""eu-1"" timed out, retrying"
            2026-12-09 01:00:05,"too old"
            """);
        Files.writeString(folder.resolve("app.log"), """
            2026-12-11T02:00:00Z ERROR [JVM-9001] java.lang.OutOfMemoryError: Java heap space
                at com.example.Orders.load(Orders.java:42)
            2026-12-11T02:00:01Z INFO restarting
            """);
        Files.writeString(folder.resolve("heap_used_percent.tsv"), "timestamp\tvalue\n1796950800000\t97\n");

        PastedInput input = PastedInput.read(folder, FRIDAY_MORNING);

        assertEquals(List.of(
            "2026-12-11 01:00:05 [ORD-5040] payment \"eu-1\" timed out, retrying",
            "2026-12-11 02:00:00 ERROR [JVM-9001] java.lang.OutOfMemoryError: Java heap space\n"
                + "    at com.example.Orders.load(Orders.java:42)",
            "2026-12-11 02:00:01 INFO restarting"), input.logLines());
        assertEquals(List.of("12-11 01:00=97"), input.metricSeries().get("heap_used_percent"));
        assertTrue(input.asFacts().contains("errors.csv: 1 log rows"), input.asFacts());
    }

    @Test
    void readsTheTimesDashboardsMightGive() {
        ZonedDateTime oneAm = LocalDateTime.parse("2026-12-11T01:00").atZone(LONDON);
        assertEquals(oneAm, PastedInput.parseTime("2026-12-11 01:00", LONDON));
        assertEquals(oneAm, PastedInput.parseTime("2026-12-11T01:00:00.000Z", LONDON));
        assertEquals(oneAm, PastedInput.parseTime("2026-12-11T02:00:00+0100", LONDON));
        assertEquals(oneAm, PastedInput.parseTime("1796950800000", LONDON));
        assertNull(PastedInput.parseTime("yesterday", LONDON));
    }
}
