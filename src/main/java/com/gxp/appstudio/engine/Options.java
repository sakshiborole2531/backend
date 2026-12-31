package com.gxp.appstudio.engine;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** The choices of a selection field. Empty Optional means the source is not available on the server. */
public final class Options {

    /** The asset that stands for exceptions to standard IT controls. It is not an application a person can ask a role on. */
    public static final String STANDARD_CONTROLS = "AS-ITX";
    private static final Set<String> BY_CODE = Set.of("currency");
    private static final Set<String> BY_ID = Set.of("location");

    private Options() {
    }

    public static Optional<List<String>> of(Map<String, Object> field, Map<String, Object> data, Lookups lookups) {
        String source = Values.text(field.get("src"));
        Map<String, Object> depends = Values.map(field.get("dep"));
        String on = Values.text(depends.get("on"));
        if ("assetrole".equals(source) || "heldrole".equals(source)) {
            Object asset = data.get(on.isEmpty() ? "asset" : on);
            Map<String, Object> row = Expression.find(lookups.master("asset"), Values.text(asset)).orElse(Map.of());
            if (row.isEmpty()) {
                return Optional.of(List.of());
            }
            return Optional.of("heldrole".equals(source)
                    ? lookups.heldRoles(Expression.employeeId(data.get("requested_for")), Values.text(row.get("code")))
                    : Values.maps(row.get("roles")).stream().filter(role -> !"Inactive".equals(role.get("st"))).map(role -> Values.text(role.get("n"))).toList());
        }
        if (source.isEmpty()) {
            if (!on.isEmpty()) {
                return Optional.of(Values.strings(Values.map(depends.get("map")).get(Values.text(data.get(on)))));
            }
            return Optional.of(Values.strings(field.get("opts")));
        }
        List<Map<String, Object>> rows = lookups.master(source).stream().filter(row -> !"Inactive".equals(row.get("st"))).toList();
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        if (!on.isEmpty()) {
            String parent = Values.text(data.get(on));
            if (parent.isEmpty()) {
                return Optional.of(List.of());
            }
            String code = Expression.find(lookups.master("plant".equals(on) ? "plant" : "department"), parent).map(row -> Values.text(row.get("code"))).orElse(null);
            return Optional.of(rows.stream().filter(row -> code != null && code.equals(row.get("parent"))).map(Options::nameOrId).toList());
        }
        if ("employee".equals(source)) {
            return Optional.of(rows.stream().map(row -> Values.text(row.get("name")) + " (" + Values.text(row.get("id")) + ")").toList());
        }
        if ("asset".equals(source)) {
            return Optional.of(rows.stream().filter(row -> !STANDARD_CONTROLS.equals(row.get("code"))).map(row -> Values.text(row.get("name"))).toList());
        }
        return Optional.of(rows.stream().map(row -> Values.text(BY_CODE.contains(source) ? row.get("code") : BY_ID.contains(source) ? row.get("id") : row.get("name"))).toList());
    }

    private static String nameOrId(Map<String, Object> row) {
        return Values.text(Values.blank(row.get("name")) ? row.get("id") : row.get("name"));
    }
}
