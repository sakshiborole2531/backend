package com.gxp.appstudio.engine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Small JSON reader and writer. The canonical form (sorted keys) is what signatures and version hashes are taken over. */
public final class Json {

    private Json() {
    }

    public static Object parse(String text) {
        Reader reader = new Reader(text);
        Object value = reader.value(0);
        reader.space();
        if (reader.at < text.length()) {
            throw new IllegalArgumentException("Unexpected text after the JSON value");
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String text) {
        if (parse(text) instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        throw new IllegalArgumentException("A JSON object is expected");
    }

    public static String canonical(Object value) {
        StringBuilder out = new StringBuilder();
        write(value, out, true);
        return out.toString();
    }

    public static String text(Object value) {
        StringBuilder out = new StringBuilder();
        write(value, out, false);
        return out.toString();
    }

    /** Deep copy of maps and lists; scalar values are immutable. */
    public static Object copy(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, item) -> copy.put(String.valueOf(key), copy(item)));
            return copy;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            list.forEach(item -> copy.add(copy(item)));
            return copy;
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> copyMap(Map<String, Object> value) {
        return (Map<String, Object>) copy(value);
    }

    private static void write(Object value, StringBuilder out, boolean sorted) {
        switch (value) {
            case null -> out.append("null");
            case Boolean flag -> out.append(flag);
            case Number number -> out.append(Values.text(number));
            case Map<?, ?> map -> {
                Map<String, Object> entries = sorted ? new TreeMap<>() : new LinkedHashMap<>();
                map.forEach((key, item) -> entries.put(String.valueOf(key), item));
                out.append('{');
                Iterator<Map.Entry<String, Object>> all = entries.entrySet().iterator();
                while (all.hasNext()) {
                    Map.Entry<String, Object> entry = all.next();
                    quote(entry.getKey(), out);
                    out.append(':');
                    write(entry.getValue(), out, sorted);
                    if (all.hasNext()) {
                        out.append(',');
                    }
                }
                out.append('}');
            }
            case Iterable<?> items -> {
                out.append('[');
                Iterator<?> all = items.iterator();
                while (all.hasNext()) {
                    write(all.next(), out, sorted);
                    if (all.hasNext()) {
                        out.append(',');
                    }
                }
                out.append(']');
            }
            default -> quote(value.toString(), out);
        }
    }

    private static void quote(String text, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    private static final class Reader {
        private static final int MAX_DEPTH = 200;
        private final String text;
        private int at;

        Reader(String text) {
            this.text = text;
        }

        void space() {
            while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0) {
                at++;
            }
        }

        char next() {
            if (at >= text.length()) {
                throw new IllegalArgumentException("The JSON text ends early");
            }
            return text.charAt(at++);
        }

        void expect(char wanted) {
            space();
            if (next() != wanted) {
                throw new IllegalArgumentException("Expected " + wanted + " at " + (at - 1));
            }
        }

        Object value(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("The JSON is nested too deeply");
            }
            space();
            if (at >= text.length()) {
                throw new IllegalArgumentException("The JSON text ends early");
            }
            char c = text.charAt(at);
            return switch (c) {
                case '{' -> object(depth);
                case '[' -> array(depth);
                case '"' -> string();
                case 't' -> word("true", true);
                case 'f' -> word("false", false);
                case 'n' -> word("null", null);
                default -> number();
            };
        }

        Object word(String word, Object value) {
            if (!text.startsWith(word, at)) {
                throw new IllegalArgumentException("Unexpected text at " + at);
            }
            at += word.length();
            return value;
        }

        Map<String, Object> object(int depth) {
            Map<String, Object> map = new LinkedHashMap<>();
            expect('{');
            space();
            if (at < text.length() && text.charAt(at) == '}') {
                at++;
                return map;
            }
            while (true) {
                space();
                String key = string();
                expect(':');
                map.put(key, value(depth + 1));
                space();
                char c = next();
                if (c == '}') {
                    return map;
                }
                if (c != ',') {
                    throw new IllegalArgumentException("Expected , or } at " + (at - 1));
                }
            }
        }

        List<Object> array(int depth) {
            List<Object> list = new ArrayList<>();
            expect('[');
            space();
            if (at < text.length() && text.charAt(at) == ']') {
                at++;
                return list;
            }
            while (true) {
                list.add(value(depth + 1));
                space();
                char c = next();
                if (c == ']') {
                    return list;
                }
                if (c != ',') {
                    throw new IllegalArgumentException("Expected , or ] at " + (at - 1));
                }
            }
        }

        String string() {
            if (next() != '"') {
                throw new IllegalArgumentException("Expected a string at " + (at - 1));
            }
            StringBuilder out = new StringBuilder();
            while (true) {
                char c = next();
                if (c == '"') {
                    return out.toString();
                }
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                char escape = next();
                switch (escape) {
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'u' -> {
                        if (at + 4 > text.length()) {
                            throw new IllegalArgumentException("The JSON text ends early");
                        }
                        out.append((char) Integer.parseInt(text.substring(at, at + 4), 16));
                        at += 4;
                    }
                    default -> out.append(escape);
                }
            }
        }

        Number number() {
            int start = at;
            while (at < text.length() && "+-0123456789.eE".indexOf(text.charAt(at)) >= 0) {
                at++;
            }
            try {
                BigDecimal number = new BigDecimal(text.substring(start, at));
                if (number.scale() <= 0 && number.precision() - number.scale() <= 18) {
                    return number.longValueExact();
                }
                return number.doubleValue();
            } catch (ArithmeticException | NumberFormatException e) {
                throw new IllegalArgumentException("Unexpected text at " + start, e);
            }
        }
    }
}
