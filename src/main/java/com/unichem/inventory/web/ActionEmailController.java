package com.unichem.inventory.web;

import com.unichem.inventory.domain.EmailConfiguration;
import com.unichem.inventory.domain.EmailOutbox;
import com.unichem.inventory.service.ActionEmailService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Generic action-driven email configuration, test email and delivery history. */
@RestController
@RequestMapping("/api/email")
public class ActionEmailController {
    private final ActionEmailService service;

    public ActionEmailController(ActionEmailService service) { this.service = service; }

    @GetMapping("/settings")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<Map<String, Object>> settings() {
        return ResponseEntity.ok(service.settings());
    }

    @PutMapping("/settings")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<Map<String, Object>> saveSettings(@RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(service.saveSettings(body));
    }

    @GetMapping("/actions")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<List<Map<String, Object>>> actions() {
        return ResponseEntity.ok(service.actions());
    }

    @GetMapping("/placeholders")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<List<String>> placeholders(@RequestParam(required = false) String action) {
        return ResponseEntity.ok(service.placeholders(action));
    }

    @GetMapping("/reports")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<List<Map<String, Object>>> reports() {
        return ResponseEntity.ok(service.reports());
    }

    @GetMapping("/configurations")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<List<EmailConfiguration>> configurations() {
        return ResponseEntity.ok(service.configurations());
    }

    @PostMapping("/configurations")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<EmailConfiguration> create(@RequestBody Map<String, Object> body) {
        return ResponseEntity.ok(service.saveConfiguration(body));
    }

    @PutMapping("/configurations/{id}")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<EmailConfiguration> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Map<String, Object> withId = new java.util.LinkedHashMap<>(body == null ? Map.of() : body);
        withId.put("id", id);
        return ResponseEntity.ok(service.saveConfiguration(withId));
    }

    @DeleteMapping("/configurations/{id}")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        service.deleteConfiguration(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/configurations/{id}/enable")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<EmailConfiguration> enable(@PathVariable Long id) {
        return ResponseEntity.ok(service.setActive(id, true));
    }

    @PostMapping("/configurations/{id}/disable")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<EmailConfiguration> disable(@PathVariable Long id) {
        return ResponseEntity.ok(service.setActive(id, false));
    }

    /** Test email. It never triggers a business action. */
    @PostMapping("/test")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<Map<String, Object>> test(@RequestBody Map<String, Object> body) {
        try {
            EmailOutbox outbox = service.sendTest(body);
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("success", true);
            response.put("message", "Test email queued successfully");
            response.put("id", outbox.getId());
            response.put("status", outbox.getStatus());
            response.put("to", outbox.getToAddress());
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            String reason = e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("success", false);
            response.put("message", "Unable to send test email: " + reason);
            return ResponseEntity.badRequest().body(response);
        }
    }

    @GetMapping("/history")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<List<EmailOutbox>> history(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String status) {
        return ResponseEntity.ok(service.history(q, status));
    }

    @GetMapping("/history/{id}")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<EmailOutbox> history(@PathVariable Long id) {
        return ResponseEntity.ok(service.historyById(id));
    }

    @GetMapping("/history/export")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<String> historyCsv(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String status) {
        String csv = service.historyCsv(service.history(q, status));
        return ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=email-history.csv")
                .header("Content-Type", "text/csv")
                .body(csv);
    }
}
