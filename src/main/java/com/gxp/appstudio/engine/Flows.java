package com.gxp.appstudio.engine;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Runs a logic flow of the Logic builder: checks, look-ups and follow-up actions of a record. */
public final class Flows {

    /** Steps this server can run. A version that uses any other step cannot be published. */
    public static final Set<String> SUPPORTED = Set.of("validate", "dup", "conflict", "capacity", "retrieve", "set", "decision", "create", "split", "notify");

    private static final Pattern REFERENCE = Pattern.compile("^\\{(\\w+)\\}$");

    /** What a flow needs to know about other records. */
    public interface Records {
        /** Id of an open record with the same values, or null. */
        String duplicate(Map<String, Object> values);

        List<Schedule.Slot> slots();
    }

    public record NewRecord(String applicationId, String formId, Map<String, Object> data, String notifyRole) {
    }

    public static final class Result {
        public String stop;
        public final Map<String, Object> set = new LinkedHashMap<>();
        public final List<String> warnings = new ArrayList<>();
        public final List<Rules.Notice> notices = new ArrayList<>();
        public final List<NewRecord> create = new ArrayList<>();
    }

    private Flows() {
    }

    public static Result run(Map<String, Object> flow, FormDefinition form, String recordId, Map<String, Object> input, Lookups lookups, Records records) {
        Map<String, Object> data = new LinkedHashMap<>(input);
        Result result = new Result();
        for (Map<String, Object> step : Values.maps(flow.get("steps"))) {
            String message = Values.text(step.get("msg"));
            switch (Values.text(step.get("t"))) {
                case "validate" -> {
                    if (condition(data, step.get("if"), lookups)) {
                        result.stop = message.isEmpty() ? "Validation failed." : message;
                    }
                }
                case "dup" -> duplicate(step, message, data, records, result);
                case "conflict" -> conflict(form, recordId, message, data, records, result);
                case "capacity" -> capacity(step, form, recordId, data, lookups, result);
                case "retrieve" -> {
                    Object value = Expression.find(lookups.master(Values.text(step.get("m"))), Values.text(data.get(Values.text(step.get("key")))))
                            .map(row -> row.get(Values.text(step.get("get")))).orElse("");
                    set(result, data, Values.text(step.get("into")), value);
                }
                case "set" -> set(result, data, Values.text(step.get("k")), Expression.evaluate(Values.text(step.get("x")), data, lookups));
                case "decision" -> {
                    if (!condition(data, step.get("if"), lookups)) {
                        return result;
                    }
                }
                case "create" -> result.create.add(new NewRecord(Values.text(step.get("app")), Values.text(step.get("form")),
                        mapped(Values.text(step.get("map")), data, lookups), Values.text(step.get("role"))));
                case "split" -> split(step, data, result);
                case "notify" -> result.notices.add(new Rules.Notice(Values.text(step.get("role")), message));
                default -> throw new IllegalArgumentException("The logic flow step " + step.get("t") + " is not available on the server");
            }
            if (result.stop != null) {
                return result;
            }
        }
        return result;
    }

    private static void set(Result result, Map<String, Object> data, String key, Object value) {
        data.put(key, value);
        result.set.put(key, value);
    }

    private static boolean condition(Map<String, Object> data, Object condition, Lookups lookups) {
        List<?> parts = Values.list(condition);
        if (parts.isEmpty() || Values.blank(parts.getFirst())) {
            return true;
        }
        Object right = parts.size() > 2 ? parts.get(2) : null;
        Matcher reference = REFERENCE.matcher(Values.text(right).strip());
        if (reference.matches()) {
            right = data.get(reference.group(1));
        }
        return Conditions.test(data.get(Values.text(parts.get(0))), Values.text(parts.get(1)), right, lookups.today());
    }

    private static void duplicate(Map<String, Object> step, String message, Map<String, Object> data, Records records, Result result) {
        Map<String, Object> values = new LinkedHashMap<>();
        Values.strings(step.get("keys")).stream().filter(key -> !Values.text(data.get(key)).isEmpty()).forEach(key -> values.put(key, data.get(key)));
        String found = values.isEmpty() ? null : records.duplicate(values);
        if (found != null) {
            result.stop = (message.isEmpty() ? "A record with the same values exists:" : message) + " " + found + ".";
        }
    }

    private static void conflict(FormDefinition form, String recordId, String message, Map<String, Object> data, Records records, Result result) {
        Schedule.Slot own = Schedule.slot(form, recordId, data);
        if (own == null || Values.truthy(form.schedule().get("many"))) {
            return;
        }
        List<String> hits = records.slots().stream().filter(slot -> !slot.recordId().equals(recordId) && slot.overlaps(own))
                .map(slot -> slot.recordId() + " (" + slot.start() + " to " + slot.end() + ")").toList();
        if (!hits.isEmpty()) {
            result.stop = (message.isEmpty() ? "The allocation overlaps" : message) + " " + String.join(", ", hits) + ".";
        }
    }

    private static void capacity(Map<String, Object> step, FormDefinition form, String recordId, Map<String, Object> data, Lookups lookups, Result result) {
        Schedule.Slot own = Schedule.slot(form, recordId, data);
        if (own == null) {
            return;
        }
        Map<String, Object> line = Expression.find(lookups.master("line"), own.resource()).orElse(Map.of());
        Double capacity = Values.number(line.get("cap"));
        if (capacity == null || capacity == 0) {
            return;
        }
        long percent = Math.round(own.quantity() / own.days() / capacity * 100);
        Double limit = Values.truthy(step.get("pct")) ? Values.number(step.get("pct")) : Double.valueOf(100);
        if (percent > limit) {
            String text = "%s needs %d%% of its daily capacity (%,d of %,d %s a day).".formatted(own.resource(), percent,
                    Math.round(own.quantity() / own.days()), Math.round(capacity), Values.truthy(line.get("unit")) ? line.get("unit") : "units");
            if ("stop".equals(step.get("mode"))) {
                result.stop = text;
            } else {
                result.warnings.add(text);
            }
        }
    }

    private static Map<String, Object> mapped(String map, Map<String, Object> data, Lookups lookups) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (String part : map.split(";")) {
            int equals = part.indexOf('=');
            if (equals > 0) {
                values.put(part.substring(0, equals).strip(), Expression.evaluate(part.substring(equals + 1).strip(), data, lookups));
            }
        }
        return values;
    }

    /** Splits a monthly plan into one draft schedule for each product line and week. */
    private static void split(Map<String, Object> step, Map<String, Object> data, Result result) {
        String month = Values.text(data.get(Values.text(step.get("month"))));
        if (month.length() < 7) {
            return;
        }
        List<Schedule.Week> weeks = Schedule.weeks(LocalDate.parse(month.substring(0, 7) + "-01"));
        for (Map<String, Object> row : Values.maps(data.get(Values.text(step.get("grid"))))) {
            Double quantity = Values.number(row.get("quantity"));
            if (quantity == null || quantity == 0) {
                continue;
            }
            for (Schedule.Week week : weeks) {
                Map<String, Object> values = new LinkedHashMap<>();
                values.put("plant", data.getOrDefault("plant", ""));
                values.put("product", row.getOrDefault("product", ""));
                values.put("production_line", row.getOrDefault("production_line", ""));
                values.put("shift", "All day");
                values.put("planned_start", week.start().toString());
                values.put("planned_end", week.end().toString());
                values.put("planned_quantity", Math.round(quantity / weeks.size()));
                values.put("sales_order", row.getOrDefault("sales_order", ""));
                values.put("batch_number", "");
                result.create.add(new NewRecord(Values.text(step.get("app")), Values.text(step.get("form")), values, ""));
            }
        }
    }
}
