package com.gxp.appstudio.engine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

/** Works out what happens next in an approval workflow. It holds no state; the caller stores the result. */
public final class Workflow {

    public static final int DEFAULT_HOURS = 48;

    /** Who has to act: role, dept, manager, user, mf (a person named in master data) or timer. */
    public record Task(String stepId, String name, String actorType, String actorValue, int hours, String meaning,
            boolean signature, boolean justification, String escalateTo) {
    }

    public enum Kind { BRANCH, NOTE, CONNECTOR }

    public record Event(Kind kind, String text, Map<String, Object> step) {
    }

    public record Advance(List<Event> events, List<Task> tasks, List<Map<String, Object>> queue) {
        public boolean completed() {
            return tasks.isEmpty();
        }
    }

    private Workflow() {
    }

    /** The steps of a new submission. Extra approvals from rules come first. */
    public static List<Map<String, Object>> start(FormDefinition form, Rules.Result submitRules) {
        LinkedList<Map<String, Object>> queue = new LinkedList<>();
        form.workflow().forEach(step -> queue.add(Json.copyMap(step)));
        submitRules.route.forEach((role, escalation) -> {
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("id", "rule");
            step.put("t", "approval");
            step.put("n", (escalation ? "Escalated review by " : "Added review by ") + role);
            step.put("by", List.of("role", role));
            step.put("sla", 24);
            step.put("mean", "Reviewed");
            step.put("es", 1);
            queue.addFirst(step);
        });
        return queue;
    }

    public static Advance advance(List<Map<String, Object>> waiting, Map<String, Object> data, Lookups lookups) {
        LinkedList<Map<String, Object>> queue = new LinkedList<>(waiting);
        List<Event> events = new ArrayList<>();
        List<Task> tasks = new ArrayList<>();
        while (!queue.isEmpty() && tasks.isEmpty()) {
            Map<String, Object> step = queue.removeFirst();
            switch (Values.text(step.get("t"))) {
                case "cond" -> {
                    boolean yes = Conditions.all(step.get("if"), Values.truthy(step.get("any")), data, lookups.today());
                    events.add(new Event(Kind.BRANCH, step.get("n") + ": " + (yes ? "Yes" : "No"), step));
                    queue.addAll(0, Values.maps(step.get(yes ? "then" : "els")));
                }
                case "note" -> events.add(new Event(Kind.NOTE, Values.text(step.get("n")), step));
                case "api" -> events.add(new Event(Kind.CONNECTOR, Values.text(step.getOrDefault("conn", "REST API")), step));
                case "delay" -> tasks.add(task(step, List.of("timer", "System"), 24));
                case "parallel" -> Values.list(step.get("bys")).forEach(by -> tasks.add(task(step, Values.list(by), DEFAULT_HOURS)));
                case "approval" -> tasks.add(task(step, Values.list(step.get("by")), DEFAULT_HOURS));
                default -> throw new IllegalArgumentException("Unknown workflow step " + step.get("t"));
            }
        }
        return new Advance(events, tasks, new ArrayList<>(queue));
    }

    private static Task task(Map<String, Object> step, List<?> by, int defaultHours) {
        Object hours = step.get("sla");
        Object signature = step.get("es");
        return new Task(Values.text(step.get("id")), Values.text(step.get("n")), Values.text(by.get(0)), by.size() > 1 ? Values.text(by.get(1)) : "",
                Values.truthy(hours) ? Values.number(hours).intValue() : defaultHours,
                Values.truthy(step.get("mean")) ? Values.text(step.get("mean")) : "Approved",
                signature == null || Values.truthy(signature), Values.truthy(step.get("jr")), Values.text(step.get("esc")));
    }
}
