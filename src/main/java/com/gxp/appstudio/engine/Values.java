package com.gxp.appstudio.engine;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Value handling with the same results as the original browser application, so a rule or calculation
 * that was designed and validated there gives the same answer on the server.
 */
public final class Values {

    private Values() {
    }

    public static boolean blank(Object value) {
        return value == null || "".equals(value) || Boolean.FALSE.equals(value) || value instanceof List<?> list && list.isEmpty();
    }

    /** The number a value stands for, or null when it is not a number. */
    public static Double number(Object value) {
        return switch (value) {
            case null -> null;
            case Boolean flag -> flag ? 1d : 0d;
            case Number number -> number.doubleValue();
            case String text -> parse(text);
            case List<?> list -> list.isEmpty() ? (Double) 0d : list.size() == 1 && !(list.getFirst() instanceof Boolean) ? number(list.getFirst()) : null;
            default -> null;
        };
    }

    private static Double parse(String text) {
        if (text.isEmpty()) {
            return null;
        }
        String trimmed = text.strip();
        if (trimmed.isEmpty()) {
            return 0d;
        }
        if (!trimmed.matches("[-+]?(\\d+\\.?\\d*|\\.\\d+)([eE][-+]?\\d+)?")) {
            return null;
        }
        return Double.parseDouble(trimmed);
    }

    /** Text form of a value: 1.0 is "1", a list is its items joined by commas. */
    public static String text(Object value) {
        return switch (value) {
            case null -> "";
            case String text -> text;
            case Double number -> decimal(number);
            case Float number -> decimal(number.doubleValue());
            case BigDecimal number -> decimal(number.doubleValue());
            case List<?> list -> list.stream().map(Values::text).collect(Collectors.joining(","));
            case Map<?, ?> map -> "[object Object]";
            default -> value.toString();
        };
    }

    private static String decimal(double number) {
        if (number == Math.rint(number) && Math.abs(number) < 1e15) {
            return Long.toString((long) number);
        }
        return BigDecimal.valueOf(number).stripTrailingZeros().toPlainString();
    }

    public static boolean truthy(Object value) {
        return switch (value) {
            case null -> false;
            case Boolean flag -> flag;
            case Number number -> number.doubleValue() != 0 && !Double.isNaN(number.doubleValue());
            case String text -> !text.isEmpty();
            default -> true;
        };
    }

    /** Text for the audit trail: grid rows become readable lines and images are not copied. */
    public static String audit(Object value) {
        if (value == null || "".equals(value)) {
            return "";
        }
        if (value instanceof List<?> list) {
            return list.stream().map(item -> item instanceof Map<?, ?> row
                    ? row.values().stream().map(Values::text).collect(Collectors.joining(" / ")) : text(item))
                    .collect(Collectors.joining("; "));
        }
        if (value instanceof Map<?, ?> map) {
            Object name = map.get("name");
            Object hash = map.get("sha256");
            return name == null ? Json.text(map) : hash == null ? text(name) : text(name) + ", SHA-256 " + text(hash);
        }
        String text = text(value);
        return text.startsWith("data:") ? "[image]" : text;
    }

    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> maps(Object value) {
        return value instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    public static List<?> list(Object value) {
        return value instanceof List<?> list ? list : List.of();
    }

    public static List<String> strings(Object value) {
        if (blank(value) || value instanceof Number) {
            return List.of();
        }
        return value instanceof List<?> list ? list.stream().filter(item -> !blank(item)).map(Values::text).toList() : List.of(text(value));
    }
}
