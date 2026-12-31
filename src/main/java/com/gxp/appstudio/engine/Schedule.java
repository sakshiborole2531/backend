package com.gxp.appstudio.engine;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Allocation of a resource, for example a production line, over dates and shifts. */
public final class Schedule {

    public record Slot(String recordId, String resource, String shift, LocalDate start, LocalDate end, double quantity) {

        public boolean overlaps(Slot other) {
            return !resource.isEmpty() && resource.equals(other.resource) && !start.isAfter(other.end) && !other.start.isAfter(end) && sameShift(shift, other.shift);
        }

        public long days() {
            return ChronoUnit.DAYS.between(start, end) + 1;
        }
    }

    public record Week(LocalDate start, LocalDate end) {
    }

    private Schedule() {
    }

    /** The slot of a record, or null while it has no start date. */
    public static Slot slot(FormDefinition form, String recordId, Map<String, Object> data) {
        Map<String, Object> settings = form.schedule();
        String start = Values.text(data.get(Values.text(settings.get("start"))));
        if (settings.isEmpty() || start.isEmpty()) {
            return null;
        }
        String end = Values.text(data.get(Values.text(settings.get("end"))));
        LocalDate from = LocalDate.parse(start);
        LocalDate to = end.isEmpty() ? from : LocalDate.parse(end);
        Double quantity = Values.number(data.get(Values.text(settings.get("qty"))));
        return new Slot(recordId, Values.text(data.get(Values.text(settings.get("res")))), Values.text(data.get(Values.text(settings.get("shift")))),
                from, to.isBefore(from) ? from : to, quantity == null ? 0 : quantity);
    }

    private static boolean sameShift(String one, String two) {
        return one.isEmpty() || two.isEmpty() || one.equals(two) || all(one) || all(two);
    }

    private static boolean all(String shift) {
        return shift.toLowerCase(Locale.ROOT).contains("all");
    }

    /** Monday-based weeks of a month, cut at the first and last day of the month. */
    public static List<Week> weeks(LocalDate month) {
        LocalDate first = month.withDayOfMonth(1);
        LocalDate last = month.with(TemporalAdjusters.lastDayOfMonth());
        List<Week> weeks = new ArrayList<>();
        for (LocalDate monday = first.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)); !monday.isAfter(last); monday = monday.plusDays(7)) {
            LocalDate sunday = monday.plusDays(6);
            weeks.add(new Week(monday.isBefore(first) ? first : monday, sunday.isAfter(last) ? last : sunday));
        }
        return weeks;
    }
}
