package com.unichem.inventory.web;

import com.unichem.inventory.domain.EmailOutbox;
import com.unichem.inventory.service.EmailNotificationsService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** Configuration → Email Notifications. All values are backend-owned. */
@RestController
@RequestMapping("/api/email-notifications")
public class EmailNotificationsController {
    private final EmailNotificationsService service;

    public EmailNotificationsController(EmailNotificationsService service) { this.service = service; }

    @GetMapping("/config")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<Map<String, Object>> config() { return ResponseEntity.ok(service.config()); }

    @PutMapping("/config")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<Map<String, Object>> save(@RequestBody Map<String, Object> body) {
        return ResponseEntity.ok(service.saveConfig(body));
    }

    @GetMapping("/options")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<Map<String, Object>> options() { return ResponseEntity.ok(service.options()); }

    @GetMapping("/preview")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<Map<String, Object>> preview(
            @RequestParam(required = false) String event,
            @RequestParam(required = false) String businessDivision,
            @RequestParam(required = false) String plant) {
        return ResponseEntity.ok(service.preview(event, businessDivision, plant));
    }

    @PostMapping("/weekly/send-now")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<EmailOutbox> sendNow(
            @RequestParam(required = false) String event,
            @RequestParam(required = false) String businessDivision,
            @RequestParam(required = false) String plant,
            @RequestParam(required = false) String subject) {
        return ResponseEntity.ok(service.sendNow(event, businessDivision, plant, subject));
    }

    @GetMapping("/outbox")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<List<EmailOutbox>> outbox(@RequestParam(required = false) String q) {
        return ResponseEntity.ok(service.outbox(q));
    }

    @GetMapping("/outbox/export")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<String> outboxCsv(@RequestParam(required = false) String q) {
        String csv = service.outboxCsv(service.outbox(q));
        return ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=outbox.csv")
                .header("Content-Type", "text/csv")
                .body(csv);
    }

    @DeleteMapping("/outbox/{id}")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<Void> deleteOutbox(@PathVariable Long id) {
        service.deleteOutbox(id);
        return ResponseEntity.noContent().build();
    }
}
