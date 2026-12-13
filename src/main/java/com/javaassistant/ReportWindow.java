package com.javaassistant;

import java.time.Duration;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * The time the morning report covers, worked out by Java so that no LLM has to: from {@code from} until {@code now},
 * with the overnight part starting at {@code overnightFrom}. All times are in the team's time zone, so 17:00 stays
 * 17:00 when the clocks change.
 */
public record ReportWindow(ZonedDateTime from, ZonedDateTime overnightFrom, ZonedDateTime now) {

    static final DateTimeFormatter SHOWN = DateTimeFormatter.ofPattern("EEE yyyy-MM-dd HH:mm", Locale.ENGLISH);

    /**
     * @param now            when the report runs, such as 07:00 on a working day
     * @param lookBack       how far back to look, such as 24 hours
     * @param overnightStart when the overnight part begins, such as 17:00: the last such time before now
     */
    static ReportWindow ending(ZonedDateTime now, Duration lookBack, LocalTime overnightStart) {
        ZonedDateTime overnight = now.with(overnightStart);
        if (!overnight.isBefore(now)) {
            overnight = overnight.minusDays(1);
        }
        ZonedDateTime from = now.minus(lookBack);
        return new ReportWindow(from, overnight.isBefore(from) ? from : overnight, now);
    }

    boolean contains(ZonedDateTime time) {
        return !time.isBefore(from) && !time.isAfter(now);
    }

    boolean overnight(ZonedDateTime time) {
        return !time.isBefore(overnightFrom) && !time.isAfter(now);
    }

    /** How long before now, such as "4 h 22 min". */
    String before(ZonedDateTime time) {
        Duration gap = Duration.between(time, now);
        return gap.toHours() + " h " + gap.toMinutesPart() + " min";
    }

    String asFacts() {
        return "The report window, worked out by Java:\n"
            + "- now: " + SHOWN.format(now) + " (" + now.getZone().getId() + ")\n"
            + "- looking back to: " + SHOWN.format(from) + "\n"
            + "- overnight, which matters most: from " + SHOWN.format(overnightFrom) + "\n";
    }
}
