package com.unichem.inventory.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal CSV parser for AD exports, mirroring the delimiter-detecting quoted-field
 * algorithm already used by the SAP/Inventory CSV import ({@code ImportService.readCsv}).
 * Supports comma/semicolon/tab delimiters and quoted fields with embedded delimiters/newlines.
 */
final class AdCsvParser {
    private AdCsvParser() {}

    static List<List<String>> parse(byte[] bytes) throws IOException {
        return parse(new java.io.ByteArrayInputStream(bytes == null ? new byte[0] : bytes));
    }

    static List<List<String>> parse(InputStream in) throws IOException {
        String text = new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\uFEFF", "");
        String first = text.lines().findFirst().orElse("");
        long tabs = first.chars().filter(ch -> ch == '\t').count();
        long semis = first.chars().filter(ch -> ch == ';').count();
        long commas = first.chars().filter(ch -> ch == ',').count();
        char delim = tabs > commas && tabs >= semis ? '\t' : semis > commas ? ';' : ',';

        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') { cur.append('"'); i++; }
                    else quoted = false;
                } else cur.append(c);
            } else if (c == '"') {
                quoted = true;
            } else if (c == delim) {
                row.add(cur.toString()); cur.setLength(0);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                row.add(cur.toString()); rows.add(row); row = new ArrayList<>(); cur.setLength(0);
            } else cur.append(c);
        }
        if (cur.length() > 0 || !row.isEmpty()) { row.add(cur.toString()); rows.add(row); }
        // Drop fully-empty trailing rows (blank lines in exports).
        rows.removeIf(r -> r.stream().allMatch(v -> v == null || v.isBlank()));
        if (rows.isEmpty()) throw new IllegalArgumentException("Invalid CSV file: no rows found");
        return rows;
    }
}
