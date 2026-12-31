package com.gxp.appstudio.engine;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** One form of an application version: the main form, or a further form that shares the application's settings. */
public record FormDefinition(String formId, String name, Map<String, Object> config) {

    private static final Set<String> LAYOUT = Set.of("section", "page", "accordion", "cardx", "modalx", "datagrid", "mtable", "tree", "kpi",
            "chart", "gauge", "pivot", "menu", "crumbs", "navtabs", "action", "search", "filter", "groupbox", "accview", "apprlog");
    /** Values for these are always set by the server. */
    private static final Set<String> COMPUTED = Set.of("auto", "calc");

    public static FormDefinition of(Map<String, Object> application, String applicationName, String formId) {
        String wanted = formId == null ? "" : formId;
        if (wanted.isEmpty()) {
            Object title = Values.map(application.get("doc")).get("title");
            return new FormDefinition("", title == null ? applicationName : Values.text(title), application);
        }
        Map<String, Object> form = Values.maps(application.get("forms")).stream().filter(item -> wanted.equals(item.get("id"))).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("The application has no form " + wanted));
        Map<String, Object> merged = new LinkedHashMap<>(application);
        for (String key : List.of("fields", "wf", "rules", "flows", "sched", "croles", "mod", "kind")) {
            merged.remove(key);
            if (form.get(key) != null) {
                merged.put(key, form.get(key));
            }
        }
        merged.put("formCode", Values.text(form.get("code")));
        return new FormDefinition(wanted, Values.text(form.get("n")), merged);
    }

    public List<Map<String, Object>> fields() {
        return Values.maps(config.get("fields"));
    }

    public List<Map<String, Object>> inputs() {
        return fields().stream().filter(field -> !LAYOUT.contains(type(field))).toList();
    }

    public Optional<Map<String, Object>> field(String key) {
        return fields().stream().filter(field -> key.equals(field.get("k"))).findFirst();
    }

    public String label(String key) {
        return field(key).map(field -> Values.text(field.get("l"))).orElse(key);
    }

    public List<Map<String, Object>> workflow() {
        return Values.maps(config.get("wf"));
    }

    public List<Map<String, Object>> rules() {
        return Values.maps(config.get("rules"));
    }

    public List<Map<String, Object>> flows(String event) {
        return Values.maps(config.get("flows")).stream().filter(flow -> event.equals(flow.get("on")) && !Values.truthy(flow.get("off"))).toList();
    }

    public Map<String, Object> schedule() {
        return Values.map(config.get("sched"));
    }

    /** A compliance setting: esign, lock, reason or recall. */
    public boolean setting(String name) {
        return Values.truthy(Values.map(config.get("comp")).get(name));
    }

    public List<String> creatorRoles() {
        return Values.strings(config.get("croles"));
    }

    public static String type(Map<String, Object> field) {
        return Values.text(field.get("t"));
    }

    static boolean computed(Map<String, Object> field) {
        return COMPUTED.contains(type(field));
    }

    /** One line that describes a record in lists. */
    public String subject(Map<String, Object> data) {
        Object title = data.get(Values.text(schedule().get("title")));
        if (!Values.blank(title)) {
            return Values.audit(title);
        }
        return fields().stream().filter(field -> "text".equals(type(field)) && !Values.blank(data.get(field.get("k")))).findFirst()
                .or(() -> fields().stream().filter(field -> "select".equals(type(field)) && !Set.of("plant", "department").contains(Values.text(field.get("k")))
                        && !Values.blank(data.get(field.get("k")))).findFirst())
                .map(field -> Values.audit(data.get(field.get("k")))).orElse("");
    }
}
