package com.gxp.appstudio.engine;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** Conditions as [field, operator, value], used by field visibility, rules and workflow branches. */
public final class Conditions {

    private Conditions() {
    }

    public static boolean test(Object left, String operator, Object right, LocalDate today) {
        boolean blank = Values.blank(left);
        switch (operator) {
            case "is empty":
                return blank;
            case "is not empty":
                return !blank;
            case "is before today":
                return !blank && Values.text(left).compareTo(today.toString()) < 0;
            default:
        }
        Object value = Boolean.TRUE.equals(left) ? "Yes" : Boolean.FALSE.equals(left) ? "No" : left == null ? "" : left;
        if ("is one of".equals(operator)) {
            String wanted = lower(value);
            return Arrays.stream(Values.text(right).split(",", -1)).map(item -> item.strip().toLowerCase(Locale.ROOT)).anyMatch(wanted::equals);
        }
        if ("contains".equals(operator)) {
            String all = value instanceof List<?> list ? list.stream().map(Values::text).collect(Collectors.joining(";")) : Values.text(value);
            return all.toLowerCase(Locale.ROOT).contains(lower(right));
        }
        Double a = Values.number(value);
        Double b = Values.number(right);
        int order = a != null && b != null ? Double.compare(a + 0.0, b + 0.0) : lower(value).compareTo(lower(right));
        return switch (operator) {
            case "=" -> order == 0;
            case "!=" -> order != 0;
            case ">" -> !blank && order > 0;
            case "<" -> !blank && order < 0;
            case ">=" -> !blank && order >= 0;
            case "<=" -> !blank && order <= 0;
            default -> false;
        };
    }

    public static boolean test(Object condition, Map<String, Object> data, LocalDate today) {
        List<?> parts = Values.list(condition);
        return test(data.get(Values.text(parts.get(0))), Values.text(parts.get(1)), parts.size() > 2 ? parts.get(2) : null, today);
    }

    /** True when all conditions hold, or one of them when any is set. No condition means true. */
    public static boolean all(Object conditions, boolean any, Map<String, Object> data, LocalDate today) {
        List<?> list = Values.list(conditions);
        Predicate<Object> test = condition -> test(condition, data, today);
        return list.isEmpty() || (any ? list.stream().anyMatch(test) : list.stream().allMatch(test));
    }

    private static String lower(Object value) {
        return Values.text(value).toLowerCase(Locale.ROOT);
    }
}
