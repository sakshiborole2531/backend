package com.gxp.appstudio.engine;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Runs the business rules of a form for one event: change, submit, approved or schedule. */
public final class Rules {

    public record Notice(String to, String message) {
    }

    public static final class Result {
        public final Map<String, Object> set = new LinkedHashMap<>();
        public final Set<String> show = new HashSet<>();
        public final Set<String> hide = new HashSet<>();
        public final Set<String> required = new HashSet<>();
        public final List<String> block = new ArrayList<>();
        /** Roles that get an extra approval, with true for an escalation. */
        public final Map<String, Boolean> route = new LinkedHashMap<>();
        public final List<Notice> notices = new ArrayList<>();
        public final List<String> connectors = new ArrayList<>();
        public boolean lock;
    }

    private Rules() {
    }

    public static Result run(FormDefinition form, Map<String, Object> data, String event, Lookups lookups) {
        Result result = new Result();
        for (Map<String, Object> rule : form.rules()) {
            if (Values.truthy(rule.get("off")) || !event.equals(rule.get("on"))) {
                continue;
            }
            String loop = Values.text(rule.get("loop"));
            List<Map<String, Object>> rows = loop.isEmpty() ? List.of(Map.of()) : Values.maps(data.get(loop));
            for (Map<String, Object> row : rows) {
                Map<String, Object> scope = new LinkedHashMap<>(data);
                scope.putAll(row);
                boolean hit = Conditions.all(rule.get("if"), Values.truthy(rule.get("any")), scope, lookups.today());
                for (Object action : Values.list(rule.get(hit ? "do" : "els"))) {
                    apply(result, Values.list(action), scope, Values.text(rule.get("n")), lookups);
                }
            }
        }
        return result;
    }

    private static void apply(Result result, List<?> action, Map<String, Object> scope, String ruleName, Lookups lookups) {
        String target = action.size() > 1 ? Values.text(action.get(1)) : "";
        Object value = action.size() > 2 ? action.get(2) : null;
        switch (Values.text(action.get(0))) {
            case "set" -> result.set.put(target, value);
            case "calc" -> {
                Map<String, Object> all = new LinkedHashMap<>(scope);
                all.putAll(result.set);
                try {
                    result.set.put(target, Expression.evaluate(Values.text(value), all, lookups));
                } catch (IllegalArgumentException e) {
                    // A value the calculation needs is still missing. The field stays as it is, as in the designer.
                }
            }
            case "show" -> result.show.add(target);
            case "hide" -> result.hide.add(target);
            case "require" -> result.required.add(target);
            case "block" -> result.block.add(target);
            case "route" -> result.route.put(target, false);
            case "escalate" -> result.route.put(target, true);
            case "notify" -> result.notices.add(new Notice(target, Values.blank(value) ? ruleName : Values.text(value)));
            case "lock" -> result.lock = true;
            case "api" -> result.connectors.add(target);
            case "lookup" -> {
                String[] path = Values.text(value).split("\\.", 2);
                if (path.length == 2) {
                    Expression.find(lookups.master(path[0]), Values.text(scope.get(path[1])))
                            .ifPresent(row -> result.set.put(target, Values.blank(row.get("name")) ? row.get("code") : row.get("name")));
                }
            }
            default -> throw new IllegalArgumentException("Unknown rule action " + action.get(0));
        }
    }
}
