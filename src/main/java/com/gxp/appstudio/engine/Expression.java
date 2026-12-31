package com.gxp.appstudio.engine;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleBinaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Evaluates calculated fields, for example {@code DAYS({planned_start},{planned_end})+1}. Never runs code. */
public final class Expression {

    private static final Pattern TOKEN = Pattern.compile("\\{[^}]+\\}|\\d+(?:\\.\\d+)?|\"[^\"]*\"|[A-Za-z]+|<=|>=|!=|[-+*/%(),<>=]");
    private static final Pattern EMPLOYEE = Pattern.compile("E\\d+");
    private static final Set<String> COMPARE = Set.of("=", "!=", "<", ">", "<=", ">=");
    private static final int MAX_DEPTH = 60;

    private final List<String> tokens = new ArrayList<>();
    private final Map<String, Object> data;
    private final Lookups lookups;
    private int at;
    private int depth;

    private Expression(String source, Map<String, Object> data, Lookups lookups) {
        Matcher matcher = TOKEN.matcher(source);
        while (matcher.find()) {
            tokens.add(matcher.group());
        }
        this.data = data;
        this.lookups = lookups;
    }

    public static Object evaluate(String source, Map<String, Object> data, Lookups lookups) {
        Expression expression = new Expression(source, data, lookups);
        Object value = expression.compare();
        if (expression.at < expression.tokens.size()) {
            throw new IllegalArgumentException("Unexpected " + expression.tokens.get(expression.at));
        }
        if (!(value instanceof Double number)) {
            return value;
        }
        double rounded = Math.floor(number * 1e6 + 0.5) / 1e6;
        return rounded == Math.rint(rounded) && Math.abs(rounded) < 1e15 ? (Object) (long) rounded : (Object) rounded;
    }

    public static String employeeId(Object value) {
        Matcher matcher = EMPLOYEE.matcher(Values.text(value));
        return matcher.find() ? matcher.group() : "";
    }

    private String peek() {
        return at < tokens.size() ? tokens.get(at) : "";
    }

    private static double need(Object value) {
        Double number = Values.number(value);
        if (number == null) {
            throw new IllegalArgumentException("A value is missing");
        }
        return number;
    }

    private Object compare() {
        if (++depth > MAX_DEPTH) {
            throw new IllegalArgumentException("The expression is nested too deeply");
        }
        Object left = add();
        while (COMPARE.contains(peek())) {
            String operator = tokens.get(at++);
            left = Conditions.test(left, operator, add(), lookups.today());
        }
        depth--;
        return left;
    }

    private Object add() {
        Object left = multiply();
        while ("+".equals(peek()) || "-".equals(peek())) {
            boolean plus = "+".equals(tokens.get(at++));
            Object right = multiply();
            if (!plus) {
                left = need(left) - need(right);
            } else if (Values.number(left) != null && Values.number(right) != null) {
                left = Values.number(left) + Values.number(right);
            } else {
                left = Values.text(left) + Values.text(right);
            }
        }
        return left;
    }

    private Object multiply() {
        Object left = primary();
        while (Set.of("*", "/", "%").contains(peek())) {
            String operator = tokens.get(at++);
            double right = need(primary());
            double number = need(left);
            if (!"*".equals(operator) && right == 0) {
                throw new IllegalArgumentException("Division by zero");
            }
            left = "*".equals(operator) ? number * right : "/".equals(operator) ? number / right : number % right;
        }
        return left;
    }

    private Object primary() {
        if (at >= tokens.size()) {
            throw new IllegalArgumentException("The expression ends early");
        }
        String token = tokens.get(at++);
        if ("(".equals(token)) {
            Object value = compare();
            if (!")".equals(peek())) {
                throw new IllegalArgumentException("A closing bracket is missing");
            }
            at++;
            return value;
        }
        if ("-".equals(token)) {
            return -need(primary());
        }
        char first = token.charAt(0);
        if (first == '{') {
            return field(token.substring(1, token.length() - 1));
        }
        if (first == '"') {
            return token.substring(1, token.length() - 1);
        }
        if (Character.isDigit(first)) {
            return Double.parseDouble(token);
        }
        return function(token);
    }

    private Object field(String path) {
        String[] parts = path.split("\\.", 2);
        Object value = data.get(parts[0]);
        if (parts.length == 2) {
            List<Object> column = new ArrayList<>();
            for (Object row : Values.list(value)) {
                Double number = Values.number(Values.map(row).get(parts[1]));
                column.add(number == null ? 0d : number);
            }
            return column;
        }
        if (value == null || "".equals(value)) {
            return "";
        }
        Double number = Values.number(value);
        return number == null ? value : number;
    }

    private Object function(String token) {
        String name = token.toUpperCase(Locale.ROOT);
        if (!"(".equals(peek())) {
            throw new IllegalArgumentException(token + " needs brackets");
        }
        at++;
        List<Object> args = new ArrayList<>();
        while (!")".equals(peek())) {
            if (at >= tokens.size()) {
                throw new IllegalArgumentException("A closing bracket is missing");
            }
            args.add(compare());
            if (",".equals(peek())) {
                at++;
            }
        }
        at++;
        return switch (name) {
            case "SUM" -> numbers(args).stream().mapToDouble(Double::doubleValue).sum();
            case "AVG" -> numbers(args).stream().mapToDouble(Double::doubleValue).average().orElse(0);
            case "MIN" -> reduce(args, Math::min);
            case "MAX" -> reduce(args, Math::max);
            case "COUNT" -> (double) flat(args).size();
            case "ROUND" -> {
                double scale = Math.pow(10, args.size() > 1 ? need(args.get(1)) : 0);
                yield Math.floor(need(arg(args, 0)) * scale + 0.5) / scale;
            }
            case "ABS" -> Math.abs(need(arg(args, 0)));
            case "IF" -> Values.truthy(arg(args, 0)) ? arg(args, 1) : args.size() > 2 ? args.get(2) : "";
            case "DAYS" -> (double) ChronoUnit.DAYS.between(date(arg(args, 0)), date(arg(args, 1)));
            case "TODAY" -> lookups.today().toString();
            case "LEN" -> (double) Values.text(arg(args, 0)).length();
            case "CONCAT" -> flat(args).stream().map(Values::text).collect(Collectors.joining());
            case "EMPID" -> employeeId(arg(args, 0));
            case "EMPNAME" -> employeeName(employeeId(arg(args, 0)));
            case "MASTER" -> master(args);
            case "PRIVILEGED" -> privileged(arg(args, 0), arg(args, 1)) ? "Yes" : "No";
            case "SODCHECK" -> segregation(args);
            default -> throw new IllegalArgumentException("Unknown function " + token);
        };
    }

    private static Object arg(List<Object> args, int index) {
        return index < args.size() ? args.get(index) : null;
    }

    private static LocalDate date(Object value) {
        try {
            String text = Values.text(value);
            return LocalDate.parse(text.length() > 10 ? text.substring(0, 10) : text);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("A date is missing", e);
        }
    }

    private static List<Object> flat(List<Object> args) {
        List<Object> all = new ArrayList<>();
        args.forEach(arg -> {
            if (arg instanceof List<?> list) {
                all.addAll(list);
            } else {
                all.add(arg);
            }
        });
        return all;
    }

    private static List<Double> numbers(List<Object> args) {
        return flat(args).stream().filter(item -> !"".equals(item)).map(Expression::need).toList();
    }

    private static double reduce(List<Object> args, DoubleBinaryOperator pick) {
        return numbers(args).stream().mapToDouble(Double::doubleValue).reduce(pick)
                .orElseThrow(() -> new IllegalArgumentException("A value is missing"));
    }

    private String employeeName(String id) {
        return lookups.master("employee").stream().filter(row -> id.equals(row.get("id"))).map(row -> Values.text(row.get("name"))).findFirst().orElse("");
    }

    private Object master(List<Object> args) {
        String wanted = Values.text(arg(args, 1));
        if (wanted.isEmpty()) {
            return "";
        }
        return find(lookups.master(Values.text(arg(args, 0))), wanted).map(row -> row.get(Values.text(arg(args, 2)))).orElse("");
    }

    static java.util.Optional<Map<String, Object>> find(List<Map<String, Object>> rows, String wanted) {
        return rows.stream().filter(row -> wanted.equals(row.get("name")) || wanted.equals(row.get("code")) || wanted.equals(row.get("id"))).findFirst();
    }

    private Map<String, Object> asset(Object name) {
        return find(lookups.master("asset"), Values.text(name)).orElse(Map.of());
    }

    private boolean privileged(Object assetName, Object roles) {
        List<Map<String, Object>> known = Values.maps(asset(assetName).get("roles"));
        return Values.strings(roles).stream().anyMatch(role -> known.stream().anyMatch(item -> role.equals(item.get("n")) && Values.truthy(item.get("priv"))));
    }

    private String segregation(List<Object> args) {
        Map<String, Object> asset = asset(arg(args, 0));
        if (asset.isEmpty()) {
            return "None";
        }
        List<String> requested = Values.strings(arg(args, 1));
        List<String> removed = Values.strings(arg(args, 3));
        Set<String> combined = new LinkedHashSet<>(lookups.heldRoles(employeeId(arg(args, 2)), Values.text(asset.get("code"))));
        combined.removeAll(removed);
        combined.addAll(requested);
        List<String> all = List.copyOf(combined);
        List<String> conflicts = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            for (int j = i + 1; j < all.size(); j++) {
                String one = all.get(i);
                String two = all.get(j);
                if ((requested.contains(one) || requested.contains(two)) && conflict(asset, one, two)) {
                    conflicts.add(one + " with " + two);
                }
            }
        }
        return conflicts.isEmpty() ? "None" : String.join("; ", conflicts);
    }

    private static boolean conflict(Map<String, Object> asset, String one, String two) {
        List<Map<String, Object>> roles = Values.maps(asset.get("roles"));
        Map<String, Object> first = roles.stream().filter(role -> one.equals(role.get("n"))).findFirst().orElse(null);
        Map<String, Object> second = roles.stream().filter(role -> two.equals(role.get("n"))).findFirst().orElse(null);
        return first != null && second != null && (Values.strings(first.get("sod")).contains(two) || Values.strings(second.get("sod")).contains(one));
    }
}
