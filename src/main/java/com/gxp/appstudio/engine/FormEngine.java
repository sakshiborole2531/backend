package com.gxp.appstudio.engine;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Field states, calculations and validation of a form. The browser shows these results, the server decides them. */
public final class FormEngine {

    /** @param locked true while the field waits for a later workflow step */
    public record State(boolean visible, boolean readOnly, boolean required, boolean locked) {
    }

    private static final Pattern EMAIL = Pattern.compile("^\\S+@\\S+\\.\\S+$");
    private static final Set<String> CHOICES = Set.of("select", "radio", "multi");
    private static final int MAX_TEXT = 20_000;

    private final FormDefinition form;
    private final Lookups lookups;

    public FormEngine(FormDefinition form, Lookups lookups) {
        this.form = form;
        this.lookups = lookups;
    }

    /**
     * Calculates the form and returns the state of every field.
     *
     * @param data  changed in place: rule values, calculated columns and calculated fields
     * @param roles roles of the person who fills in the form
     * @param step  name of the workflow step that is being completed, or null while the initiator edits
     */
    public Map<String, State> evaluate(Map<String, Object> data, List<String> roles, String step) {
        Rules.Result rules = Rules.run(form, data, "change", lookups);
        Map<String, State> states = new LinkedHashMap<>();
        for (Map<String, Object> field : form.fields()) {
            String key = Values.text(field.get("k"));
            boolean visible = true;
            boolean readOnly = Values.truthy(field.get("ro")) || FormDefinition.computed(field);
            boolean required = Values.truthy(field.get("req"));
            if (field.get("vis") != null) {
                visible = Conditions.test(field.get("vis"), data, lookups.today());
            }
            visible = (visible || rules.show.contains(key)) && !rules.hide.contains(key);
            required |= rules.required.contains(key);
            Map<String, Object> security = Values.map(field.get("sec"));
            if (!security.isEmpty() && !roles.isEmpty()) {
                List<String> rights = roles.stream().map(role -> security.getOrDefault(role, "edit").toString()).toList();
                if (rights.stream().allMatch("hide"::equals)) {
                    visible = false;
                } else if (!rights.contains("edit")) {
                    readOnly = true;
                }
            }
            boolean locked = false;
            String at = Values.text(field.get("at"));
            if (!at.isEmpty()) {
                if (!at.equals(step)) {
                    readOnly = true;
                    required = false;
                    locked = true;
                }
            } else if (step != null) {
                readOnly = true;
            }
            states.put(key, new State(visible, readOnly, required && visible, locked));
        }
        rules.set.forEach((key, value) -> {
            if (states.containsKey(key)) {
                data.put(key, value);
            }
        });
        calculate(data);
        return states;
    }

    private void calculate(Map<String, Object> data) {
        for (Map<String, Object> field : form.fields()) {
            if (!"table".equals(FormDefinition.type(field))) {
                continue;
            }
            List<Map<String, Object>> rows = Values.maps(data.get(field.get("k")));
            for (int i = 0; i < rows.size(); i++) {
                for (Map<String, Object> column : Values.maps(field.get("cols"))) {
                    if ("calc".equals(FormDefinition.type(column)) && !Values.blank(column.get("calc"))) {
                        Map<String, Object> scope = new LinkedHashMap<>(data);
                        scope.putAll(rows.get(i));
                        scope.put("_row", i + 1);
                        rows.get(i).put(Values.text(column.get("k")), value(column, scope));
                    }
                }
            }
        }
        for (Map<String, Object> field : form.fields()) {
            if ("calc".equals(FormDefinition.type(field)) && !Values.blank(field.get("calc"))) {
                data.put(Values.text(field.get("k")), value(field, data));
            }
        }
    }

    private Object value(Map<String, Object> field, Map<String, Object> scope) {
        try {
            Object value = Expression.evaluate(Values.text(field.get("calc")), scope, lookups);
            return value == null ? "" : value;
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    /**
     * Applies what a person sent. Only fields that are visible and editable for this person at this step are taken over;
     * anything else that was sent is ignored, so a request cannot set a protected value.
     */
    public Map<String, Object> merge(Map<String, Object> stored, Map<String, Object> sent, List<String> roles, String step) {
        Map<String, State> before = evaluate(Json.copyMap(stored), roles, step);
        Map<String, Object> merged = Json.copyMap(stored);
        for (Map<String, Object> field : form.inputs()) {
            String key = Values.text(field.get("k"));
            if (sent.containsKey(key) && !before.get(key).readOnly()) {
                merged.put(key, clean(field, sent.get(key), stored.get(key)));
            }
        }
        Map<String, State> after = evaluate(merged, roles, step);
        boolean reverted = false;
        for (Map<String, Object> field : form.inputs()) {
            String key = Values.text(field.get("k"));
            if (sent.containsKey(key) && !after.get(key).visible() && !FormDefinition.computed(field)) {
                if (stored.containsKey(key)) {
                    merged.put(key, Json.copy(stored.get(key)));
                } else {
                    merged.remove(key);
                }
                reverted = true;
            }
        }
        if (reverted) {
            evaluate(merged, roles, step);
        }
        return merged;
    }

    /** Keeps only the shape a field may have: grid rows with known columns, lists of text, plain values. */
    private static Object clean(Map<String, Object> field, Object value, Object stored) {
        switch (FormDefinition.type(field)) {
            case "table":
                List<Map<String, Object>> columns = Values.maps(field.get("cols"));
                return Values.list(value).stream().map(item -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (Map<String, Object> column : columns) {
                        Object cell = Values.map(item).get(column.get("k"));
                        row.put(Values.text(column.get("k")), scalar(cell));
                    }
                    return row;
                }).collect(java.util.stream.Collectors.toCollection(java.util.ArrayList::new));
            case "multi":
                return new java.util.ArrayList<>(Values.strings(value));
            case "file", "image":
                if (Values.blank(value)) {
                    return "";
                }
                // Only a file that was uploaded through the API has an ID. Anything else keeps the stored value.
                return Values.map(value).get("id") instanceof String id ? new LinkedHashMap<String, Object>(Map.of("id", id)) : stored;
            case "otp":
                return stored;
            default:
                return scalar(value);
        }
    }

    private static Object scalar(Object value) {
        return value == null || value instanceof String || value instanceof Number || value instanceof Boolean ? value : Values.text(value);
    }

    /** Messages by field key. Empty when the form can be submitted. */
    public Map<String, String> validate(Map<String, Object> data, Map<String, State> states) {
        Map<String, String> errors = new LinkedHashMap<>();
        for (Map<String, Object> field : form.inputs()) {
            String key = Values.text(field.get("k"));
            State state = states.get(key);
            if (!state.visible() || state.readOnly() && !"calc".equals(FormDefinition.type(field))) {
                continue;
            }
            Object value = data.get(key);
            String message = state.required() && Values.blank(value) ? field.get("l") + " is required." : check(field, value, data);
            if (message.isEmpty() && "table".equals(FormDefinition.type(field))) {
                message = checkRows(field, Values.maps(value));
            }
            if (!message.isEmpty()) {
                errors.put(key, message);
            }
        }
        return errors;
    }

    private String check(Map<String, Object> field, Object value, Map<String, Object> data) {
        if (Values.blank(value)) {
            return "";
        }
        String type = FormDefinition.type(field);
        String text = Values.text(value);
        if ("number".equals(type)) {
            Double number = Values.number(value);
            if (number == null) {
                return "Enter a number.";
            }
            if (!Values.blank(field.get("min")) && number < Values.number(field.get("min"))) {
                return "Must be " + Values.text(field.get("min")) + " or more.";
            }
            if (!Values.blank(field.get("max")) && number > Values.number(field.get("max"))) {
                return "Must be " + Values.text(field.get("max")) + " or less.";
            }
        }
        if ("email".equals(type) && !EMAIL.matcher(text).matches()) {
            return "Enter a full email address.";
        }
        if (Values.truthy(field.get("minl")) && text.length() < Values.number(field.get("minl"))) {
            return "Enter at least " + Values.text(field.get("minl")) + " characters.";
        }
        double longest = Values.truthy(field.get("maxl")) ? Values.number(field.get("maxl")) : "sign".equals(type) || value instanceof List<?> || value instanceof Map<?, ?> ? Integer.MAX_VALUE : MAX_TEXT;
        if (text.length() > longest) {
            return "Keep to " + (long) longest + " characters.";
        }
        if (!Values.blank(field.get("re"))) {
            try {
                if (!Pattern.compile("^(?:" + field.get("re") + ")$").matcher(text).find()) {
                    return Values.blank(field.get("msg")) ? "The format is not valid." : Values.text(field.get("msg"));
                }
            } catch (PatternSyntaxException e) {
                return "The validation pattern is not valid.";
            }
        }
        if ("date".equals(type)) {
            return checkDate(field, text, data);
        }
        if (CHOICES.contains(type)) {
            Optional<List<String>> allowed = Options.of(field, data, lookups);
            if (allowed.isPresent() && !Values.strings(value).stream().allMatch(allowed.get()::contains)) {
                return "Choose a value from the list.";
            }
        }
        return "otp".equals(type) && !Values.truthy(Values.map(value).get("ok")) ? "Verify the code." : "";
    }

    private String checkDate(Map<String, Object> field, String text, Map<String, Object> data) {
        try {
            LocalDate.parse(text);
        } catch (java.time.format.DateTimeParseException e) {
            return "Enter a valid date.";
        }
        String today = lookups.today().toString();
        if ("today".equals(field.get("max")) && text.compareTo(today) > 0) {
            return "A future date is not allowed.";
        }
        if ("today".equals(field.get("min")) && text.compareTo(today) < 0) {
            return "A past date is not allowed.";
        }
        Object start = data.get(Values.text(field.get("after")));
        return !Values.blank(start) && text.compareTo(Values.text(start)) < 0 ? "Must not be before the start date." : "";
    }

    private String checkRows(Map<String, Object> field, List<Map<String, Object>> rows) {
        if (Values.truthy(field.get("minr")) && rows.size() < Values.number(field.get("minr"))) {
            return "Add at least " + Values.text(field.get("minr")) + " rows.";
        }
        if (Values.truthy(field.get("maxr")) && rows.size() > Values.number(field.get("maxr"))) {
            return "Keep to " + Values.text(field.get("maxr")) + " rows.";
        }
        for (int i = 0; i < rows.size(); i++) {
            for (Map<String, Object> column : Values.maps(field.get("cols"))) {
                Object value = rows.get(i).get(column.get("k"));
                String type = FormDefinition.type(column);
                boolean empty = value == null || "".equals(value) || "checkbox".equals(type) && !Values.truthy(value);
                if (Values.truthy(column.get("req")) && !"calc".equals(type) && empty) {
                    return "Row " + (i + 1) + ": " + column.get("l") + " is required.";
                }
                if ("number".equals(type) && !empty && Values.number(value) == null) {
                    return "Row " + (i + 1) + ": " + column.get("l") + " must be a number.";
                }
                if (("select".equals(type) || "master".equals(type)) && !empty
                        && !Options.of(column, rows.get(i), lookups).map(allowed -> allowed.contains(Values.text(value))).orElse(true)) {
                    return "Row " + (i + 1) + ": " + column.get("l") + ": choose a value from the list.";
                }
            }
        }
        return "";
    }
}
