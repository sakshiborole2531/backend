package com.gxp.appstudio.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Compares this engine with results that were recorded from the original HTML application. */
class ParityTest {

    private static Map<String, Object> demo;
    private static Map<String, Object> parity;
    private static Lookups lookups;

    static Map<String, Object> read(String resource) throws IOException {
        try (InputStream in = new GZIPInputStream(ParityTest.class.getResourceAsStream(resource))) {
            return Json.parseObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @BeforeAll
    static void load() throws IOException {
        demo = read("/demo/workspace.json.gz");
        parity = read("/parity/cases.json.gz");
        LocalDate today = LocalDate.parse((String) parity.get("today"));
        lookups = new Lookups() {
            @Override
            public List<Map<String, Object>> master(String type) {
                return Values.maps(Values.map(demo.get("m")).get(type));
            }

            @Override
            public List<String> heldRoles(String employeeId, String assetCode) {
                return Values.maps(demo.get("acc")).stream().filter(item -> "Active".equals(item.get("st")) && employeeId.equals(item.get("emp")) && assetCode.equals(item.get("asset")))
                        .map(item -> (String) item.get("role")).toList();
            }

            @Override
            public LocalDate today() {
                return today;
            }
        };
    }

    private static Map<String, Object> liveConfig(Map<String, Object> app) {
        return Values.maps(app.get("versions")).stream().filter(version -> app.get("live").equals(version.get("v"))).map(version -> Values.map(version.get("cfg"))).findFirst().orElseThrow();
    }

    private static Map<String, FormDefinition> forms() {
        Map<String, FormDefinition> forms = new LinkedHashMap<>();
        for (Map<String, Object> app : Values.maps(demo.get("apps"))) {
            Map<String, Object> config = liveConfig(app);
            forms.put(app.get("code") + "|", FormDefinition.of(config, (String) app.get("name"), ""));
            for (Map<String, Object> form : Values.maps(config.get("forms"))) {
                forms.put(app.get("code") + "|" + form.get("id"), FormDefinition.of(config, "", (String) form.get("id")));
            }
        }
        return forms;
    }

    @Test
    void expressionsAndConditionsMatch() {
        Map<String, Object> data = Values.map(parity.get("D"));
        List<String> wrong = new ArrayList<>();
        for (Map<String, Object> item : Values.maps(parity.get("exprs"))) {
            String got;
            try {
                got = Json.text(Expression.evaluate((String) item.get("x"), data, lookups));
            } catch (IllegalArgumentException e) {
                got = "error";
            }
            String want = Boolean.TRUE.equals(item.get("err")) ? "error" : Json.text(item.get("r"));
            if (!want.equals(got)) {
                wrong.add(item.get("x") + " wanted " + want + " got " + got);
            }
        }
        for (Object item : Values.list(parity.get("tests"))) {
            List<?> test = Values.list(item);
            if (Conditions.test(test.get(0), (String) test.get(1), test.get(2), lookups.today()) != (Boolean) test.get(3)) {
                wrong.add(Json.text(test));
            }
        }
        assertEquals(List.of(), wrong);
    }

    @Test
    void formsMatch() {
        Map<String, FormDefinition> forms = forms();
        List<String> wrong = new ArrayList<>();
        List<Map<String, Object>> cases = Values.maps(parity.get("cases"));
        for (Map<String, Object> item : cases) {
            FormDefinition form = forms.get(item.get("app") + "|" + item.get("form"));
            Map<String, Object> data = Json.copyMap(Values.map(item.get("input")));
            FormEngine engine = new FormEngine(form, lookups);
            Map<String, FormEngine.State> states = engine.evaluate(data, Values.strings(item.get("roles")), (String) item.get("step"));
            String name = item.get("app") + " " + data.get("record_number") + " " + item.get("step");
            if (!Json.canonical(item.get("output")).equals(Json.canonical(data))) {
                wrong.add(name + "\n want " + Json.canonical(item.get("output")) + "\n got  " + Json.canonical(data));
            }
            Values.map(item.get("states")).forEach((key, want) -> {
                FormEngine.State state = states.get(key);
                List<Boolean> got = List.of(state.visible(), state.readOnly(), state.required());
                if (!got.equals(want)) {
                    wrong.add(name + " state " + key + " wanted " + want + " got " + got);
                }
            });
            Map<String, Object> errors = new LinkedHashMap<>(engine.validate(data, states));
            // The server also rejects values that are not in the list; the browser application did not check that.
            errors.values().removeIf(message -> message.toString().toLowerCase(java.util.Locale.ROOT).endsWith("choose a value from the list."));
            if (!Json.canonical(item.get("errors")).equals(Json.canonical(errors))) {
                wrong.add(name + " errors wanted " + Json.text(item.get("errors")) + " got " + Json.text(errors));
            }
            Values.map(item.get("options")).forEach((key, want) -> Options.of(form.field(key).orElseThrow(), data, lookups).ifPresent(got -> {
                if (!Json.text(want).equals(Json.text(got))) {
                    wrong.add(name + " options " + key + " wanted " + Json.text(want) + " got " + Json.text(got));
                }
            }));
        }
        assertTrue(cases.size() > 100);
        assertEquals(List.of(), wrong.stream().limit(5).toList(), wrong.size() + " differences");
    }

    @Test
    void auditChainAndSignaturesVerify() {
        String previous = Hashes.FIRST;
        for (Map<String, Object> entry : Values.maps(demo.get("audit"))) {
            assertEquals(previous, entry.get("prev"));
            previous = Hashes.audit(previous, ((Number) entry.get("n")).longValue(), ((Number) entry.get("ts")).longValue(), Values.text(entry.get("u")), Values.text(entry.get("act")),
                    Values.text(entry.get("app")), Values.text(entry.get("ref")), Values.text(entry.get("field")), Values.text(entry.get("old")), Values.text(entry.get("nw")), Values.text(entry.get("why")));
            assertEquals(entry.get("hash"), previous, "entry " + entry.get("n"));
        }
        for (Map<String, Object> item : Values.maps(demo.get("sigs"))) {
            assertEquals(item.get("sh"), Hashes.signature(Values.text(item.get("id")), Values.text(item.get("u")), Values.text(item.get("name")), Values.text(item.get("ref")),
                    Values.text(item.get("rev")), Values.text(item.get("mean")), Values.text(item.get("dh")), Values.text(item.get("c")), ((Number) item.get("ts")).longValue()));
        }
    }

    @Test
    void workflowsRunToTheEnd() {
        forms().forEach((name, form) -> {
            List<Map<String, Object>> queue = Workflow.start(form, new Rules.Result());
            int steps = 0;
            while (true) {
                Workflow.Advance advance = Workflow.advance(queue, Map.of(), lookups);
                if (advance.completed()) {
                    break;
                }
                queue = advance.queue();
                assertTrue(++steps < 50, name);
            }
        });
    }

    @Test
    void protectedFieldsCannotBeSet() {
        FormDefinition form = forms().get("PSC|");
        FormEngine engine = new FormEngine(form, lookups);
        Map<String, Object> merged = engine.merge(Map.of("schedule_number", "PSC-1"), Map.of("schedule_number", "HACK", "actual_quantity", 5, "schedule_status", "Completed", "unit", "x",
                "planned_quantity", 10, "unknown", "y"), List.of("Plant Planner"), null);
        assertEquals("PSC-1", merged.get("schedule_number"));
        assertEquals(10, merged.get("planned_quantity"));
        assertEquals("", merged.get("unit"));
        assertEquals(null, merged.get("actual_quantity"));
        assertEquals(null, merged.get("unknown"));
    }
}
