package com.gxp.appstudio.web;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

final class Csv {

    private Csv() {
    }

    static ResponseEntity<byte[]> file(String name, List<List<String>> rows) {
        String text = "\uFEFF" + rows.stream().map(row -> row.stream().map(Csv::cell).collect(Collectors.joining(","))).collect(Collectors.joining("\r\n"));
        return ResponseEntity.ok().contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name).build().toString()).body(text.getBytes(StandardCharsets.UTF_8));
    }

    /** Text that a spreadsheet would run as a formula gets a leading apostrophe. Plain numbers stay numbers. */
    static String cell(String value) {
        String text = !value.isEmpty() && "=+-@\t\r".indexOf(value.charAt(0)) >= 0 && !value.matches("[-+]?\\d+(\\.\\d+)?") ? "'" + value : value;
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }
}
