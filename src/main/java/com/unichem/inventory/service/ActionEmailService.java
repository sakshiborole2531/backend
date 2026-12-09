package com.unichem.inventory.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unichem.inventory.domain.AppSetting;
import com.unichem.inventory.domain.EmailConfiguration;
import com.unichem.inventory.domain.EmailOutbox;
import com.unichem.inventory.dto.EmailRequest;
import com.unichem.inventory.repo.AppSettingRepository;
import com.unichem.inventory.repo.EmailConfigurationRepository;
import com.unichem.inventory.repo.EmailOutboxRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.stream.Collectors;

/**
 * Generic, action-driven email configuration and delivery history.
 *
 * The frontend only reads backend-owned options and writes configuration values. Delivery
 * credentials, SMTP, queue and report generation remain server-side concerns.
 */
@Service
public class ActionEmailService {
    private static final String SETTINGS_KEY = "emailNotificationSettings";
    private static final String ACTION_OPTIONS_KEY = "emailActionOptions";
    private static final String REPORT_OPTIONS_KEY = "emailReportOptions";
    private static final Logger log = LoggerFactory.getLogger(ActionEmailService.class);
    private static final Pattern EMAIL = Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");
    private static final Set<String> TYPES = Set.of("NOTIFICATION_ONLY", "EMAIL_WITH_REPORT");

    private final AppSettingRepository settings;
    private final EmailConfigurationRepository configurations;
    private final EmailOutboxRepository outbox;
    private final EmailService emailService;
    private final CurrentUserService current;
    private final ObjectMapper mapper;
    private final String fromEmail;

    public ActionEmailService(AppSettingRepository settings, EmailConfigurationRepository configurations,
                              EmailOutboxRepository outbox, EmailService emailService, CurrentUserService current, ObjectMapper mapper,
                              @Value("${app.mail.from:sojal.gupta@unichemlabs.com}") String fromEmail) {
        this.settings = settings;
        this.configurations = configurations;
        this.outbox = outbox;
        this.emailService = emailService;
        this.current = current;
        this.mapper = mapper;
        this.fromEmail = fromEmail;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> settings() {
        Map<String, Object> stored = readMap(SETTINGS_KEY);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", Boolean.TRUE.equals(stored.get("enabled")));
        result.put("fromEmail", fromEmail);
        result.put("fromEmailReadOnly", true);
        result.put("delivery", "BACKEND_QUEUE");
        result.put("deliveryLabel", "Backend email service");
        result.put("queue", "OUTBOX");
        result.put("queueLabel", "Backend outbox queue");
        result.put("credentialsExposed", false);
        result.put("updatedAt", stored.get("updatedAt"));
        result.put("updatedBy", stored.get("updatedBy"));
        return result;
    }

    @Transactional
    public Map<String, Object> saveSettings(Map<String, Object> body) {
        Map<String, Object> existing = readMap(SETTINGS_KEY);
        existing.put("enabled", Boolean.TRUE.equals(body == null ? null : body.get("enabled")));
        // The From address is deliberately not editable by the UI.
        existing.put("fromEmail", fromEmail);
        existing.put("updatedAt", OffsetDateTime.now().toString());
        existing.put("updatedBy", currentUsernameOrSystem());
        writeJson(SETTINGS_KEY, existing);
        return settings();
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> actions() {
        List<Map<String, Object>> list = mapList(readJson(ACTION_OPTIONS_KEY));
        return list.stream().map(a -> {
            Map<String, Object> row = new LinkedHashMap<>(a);
            row.putIfAbsent("placeholders", List.of());
            row.putIfAbsent("module", "Application");
            // Normalize user.created placeholders to the safe, documented set (no password/token/secret).
            if ("user.created".equalsIgnoreCase(str(row.get("key")))) {
                row.put("placeholders", List.of("user.name", "user.username", "user.email", "user.id", "date"));
                row.put("label", str(row.get("label")).isBlank() ? "User Created" : row.get("label"));
            }
            return row;
        }).toList();
    }

    @Transactional(readOnly = true)
    public List<String> placeholders(String actionKey) {
        return actions().stream()
                .filter(a -> str(a.get("key")).equalsIgnoreCase(str(actionKey)))
                .findFirst()
                .map(a -> stringList(a.get("placeholders")))
                .orElseGet(List::of);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> reports() {
        return mapList(readJson(REPORT_OPTIONS_KEY)).stream().map(r -> {
            Map<String, Object> row = new LinkedHashMap<>(r);
            row.putIfAbsent("formats", List.of("PDF", "EXCEL"));
            return row;
        }).toList();
    }

    @Transactional(readOnly = true)
    public List<EmailConfiguration> configurations() {
        return configurations.findAllByOrderByUpdatedAtDescIdDesc();
    }

    @Transactional
    public EmailConfiguration saveConfiguration(Map<String, Object> body) {
        Map<String, Object> in = body == null ? Map.of() : body;
        Long id = longValue(in.get("id"));
        EmailConfiguration c = id == null ? new EmailConfiguration()
                : configurations.findById(id).orElseThrow(() -> new IllegalArgumentException("Email configuration not found"));

        String actionKey = str(in.get("actionKey")).trim();
        if (actionKey.isEmpty()) throw new IllegalArgumentException("Trigger/action is required");

        String emailType = normalizeType(str(in.get("emailType")));
        String to = normalizeEmails(in.get("recipientsTo"), "To", true);
        String cc = normalizeEmails(in.get("recipientsCc"), "CC", true);
        String bcc = normalizeEmails(in.get("recipientsBcc"), "BCC", true);
        String subject = str(in.get("subject")).trim();
        String text = str(in.get("body"));
        boolean active = bool(in.get("active"), true);

        if (active && to.isBlank()) throw new IllegalArgumentException("At least one To recipient is required for an active rule");
        if (subject.isEmpty()) throw new IllegalArgumentException("Subject is required");
        if (text.isBlank()) throw new IllegalArgumentException("Email body is required");

        String reportName = str(in.get("reportName")).trim();
        String reportFormat = str(in.get("reportFormat")).trim().toUpperCase(Locale.ROOT);
        if ("EMAIL_WITH_REPORT".equals(emailType)) {
            if (reportName.isEmpty()) throw new IllegalArgumentException("Report name is required for Email + Report");
            final String requestedReport = reportName;
            Map<String, Object> report = reports().stream()
                    .filter(r -> str(r.get("key")).equalsIgnoreCase(requestedReport))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown report: " + requestedReport));
            List<String> formats = stringList(report.get("formats")).stream().map(s -> s.toUpperCase(Locale.ROOT)).toList();
            if (reportFormat.isEmpty()) reportFormat = formats.contains("PDF") ? "PDF" : formats.get(0);
            if (!formats.contains(reportFormat)) {
                throw new IllegalArgumentException("Report format " + reportFormat + " is not supported for this report");
            }
        } else {
            reportName = "";
            reportFormat = "";
        }

        c.setActionKey(actionKey);
        c.setActionLabel(actionLabel(actionKey));
        c.setEmailType(emailType);
        c.setRecipientsTo(to);
        c.setRecipientsCc(cc);
        c.setRecipientsBcc(bcc);
        c.setSubject(subject);
        c.setBody(text);
        c.setReportName(reportName);
        c.setReportFormat(reportFormat);
        c.setActive(active);
        c.setUpdatedAt(OffsetDateTime.now());
        c.setUpdatedBy(currentUsernameOrSystem());
        if (c.getCreatedAt() == null) c.setCreatedAt(OffsetDateTime.now());
        return configurations.save(c);
    }

    @Transactional
    public EmailConfiguration setActive(Long id, boolean active) {
        EmailConfiguration c = configurations.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Email configuration not found"));
        c.setActive(active);
        c.setUpdatedAt(OffsetDateTime.now());
        c.setUpdatedBy(currentUsernameOrSystem());
        return configurations.save(c);
    }

    @Transactional
    public void deleteConfiguration(Long id) {
        if (!configurations.existsById(id)) throw new IllegalArgumentException("Email configuration not found");
        configurations.deleteById(id);
    }

    /**
     * Queues a test message. The test never invokes a business action; report metadata is
     * prepared by the backend when Email + Report is selected.
     */
    @Transactional
    public EmailOutbox sendTest(Map<String, Object> body) {
        Map<String, Object> in = body == null ? Map.of() : body;
        String to = normalizeEmails(in.get("to"), "Test recipient", false);
        if (to.isBlank()) throw new IllegalArgumentException("Test recipient is required");

        Object rawRule = in.get("config") != null ? in.get("config") : in.get("rule");
        Map<String, Object> rule = rawRule instanceof Map<?, ?> m ? castMap(m) : Map.of();
        String actionKey = str(rule.get("actionKey")).trim();
        String actionLabel = actionKey.isBlank() ? "Test Email" : actionLabel(actionKey);
        String emailType = normalizeType(str(rule.get("emailType")));
        String reportName = str(rule.get("reportName")).trim();
        String reportFormat = str(rule.get("reportFormat")).trim().toUpperCase(Locale.ROOT);
        if ("EMAIL_WITH_REPORT".equals(emailType)) {
            if (reportName.isBlank()) throw new IllegalArgumentException("Select a report before sending a report test email");
            if (reportFormat.isBlank()) throw new IllegalArgumentException("Select a report format before sending a report test email");
        } else {
            reportName = "";
            reportFormat = "";
        }

        String subject = str(rule.get("subject")).trim();
        if (subject.isBlank()) subject = "Test email — " + actionLabel;
        else if (!subject.toLowerCase(Locale.ROOT).startsWith("test")) subject = "Test — " + subject;
        String text = str(rule.get("body"));
        if (text.isBlank()) {
            text = "This is a test email from the Unichem Inventory email notification service.";
        } else {
            text = "This is a test email. No business action was triggered.\n\n" + text;
        }

        EmailRequest emailRequest = new EmailRequest(
                to,
                normalizeEmails(rule.get("recipientsCc"), "CC"),
                normalizeEmails(rule.get("recipientsBcc"), "BCC"),
                subject,
                text,
                actionKey,
                null,
                "EMAIL_WITH_REPORT".equals(emailType) ? reportName : null,
                "EMAIL_WITH_REPORT".equals(emailType) ? reportFormat : null,
                java.util.List.of(),
                null);
        return emailService.queueEmail(emailRequest, actionKey, actionKey, actionLabel, currentUsernameOrSystem());
    }

    @Transactional(readOnly = true)
    public EmailOutbox historyById(Long id) {
        return outbox.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Email history not found"));
    }

    @Transactional(readOnly = true)
    public List<EmailOutbox> history(String q, String status) {
        String needle = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        String statusFilter = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        return outbox.findAllByOrderByAtDesc().stream().filter(o -> {
            if (!statusFilter.isBlank() && !statusFilter.equalsIgnoreCase(str(o.getStatus()))) return false;
            if (needle.isEmpty()) return true;
            return str(o.getActionLabel()).toLowerCase(Locale.ROOT).contains(needle)
                    || str(o.getActionKey()).toLowerCase(Locale.ROOT).contains(needle)
                    || str(o.getEvent()).toLowerCase(Locale.ROOT).contains(needle)
                    || str(o.getToAddress()).toLowerCase(Locale.ROOT).contains(needle)
                    || str(o.getCc()).toLowerCase(Locale.ROOT).contains(needle)
                    || str(o.getBcc()).toLowerCase(Locale.ROOT).contains(needle)
                    || str(o.getSubject()).toLowerCase(Locale.ROOT).contains(needle)
                    || str(o.getNotificationType()).toLowerCase(Locale.ROOT).contains(needle)
                    || str(o.getAttachmentFormat()).toLowerCase(Locale.ROOT).contains(needle)
                    || str(o.getStatus()).toLowerCase(Locale.ROOT).contains(needle)
                    || str(o.getByUser()).toLowerCase(Locale.ROOT).contains(needle);
        }).toList();
    }

    @Transactional(readOnly = true)
    public String historyCsv(List<EmailOutbox> rows) {
        StringBuilder sb = new StringBuilder("Date/Time,Action,Recipient,Type,Attachment,Status,By,Subject,Error\n");
        for (EmailOutbox o : rows) {
            sb.append(csv(str(o.getAt()))).append(',')
                    .append(csv(o.getActionLabel() != null ? o.getActionLabel() : str(o.getEvent()))).append(',')
                    .append(csv(str(o.getToAddress()))).append(',')
                    .append(csv(str(o.getNotificationType()))).append(',')
                    .append(csv(str(o.getAttachmentFormat()))).append(',')
                    .append(csv(str(o.getStatus()))).append(',')
                    .append(csv(str(o.getByUser()))).append(',')
                    .append(csv(str(o.getSubject()))).append(',')
                    .append(csv(str(o.getErrorMessage()))).append('\n');
        }
        return sb.toString();
    }

    private String actionLabel(String actionKey) {
        return actions().stream()
                .filter(a -> str(a.get("key")).equalsIgnoreCase(actionKey))
                .map(a -> str(a.get("label")))
                .filter(s -> !s.isBlank())
                .findFirst()
                .orElse(actionKey);
    }

    private String normalizeType(String raw) {
        String v = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT).replace(' ', '_').replace('+', '_');
        if (v.contains("REPORT")) return "EMAIL_WITH_REPORT";
        if (TYPES.contains(v)) return v;
        if (v.isBlank()) return "NOTIFICATION_ONLY";
        throw new IllegalArgumentException("Unknown email type: " + raw);
    }

    private String normalizeEmails(Object value, String field) {
        return normalizeEmails(value, field, true);
    }

    private String normalizeEmails(Object value, String field, boolean allowRecipientPlaceholders) {
        List<String> parts = new ArrayList<>();
        if (value instanceof List<?> list) {
            list.forEach(v -> parts.add(str(v)));
        } else {
            parts.add(str(value));
        }
        List<String> clean = new ArrayList<>();
        for (String raw : parts) {
            if (raw == null) continue;
            for (String piece : raw.split("[,;\\n]")) {
                String email = piece.trim();
                if (email.isEmpty()) continue;
                if (allowRecipientPlaceholders && isRecipientPlaceholder(email)) {
                    if (!clean.contains(email)) clean.add(email);
                    continue;
                }
                if (!EMAIL.matcher(email).matches()) throw new IllegalArgumentException("Invalid " + field + " email address: " + email);
                if (!clean.contains(email)) clean.add(email);
            }
        }
        return String.join(", ", clean);
    }

    private Map<String, Object> readMap(String key) {
        String raw = settings.findById(key).map(AppSetting::getValue).orElse("");
        if (raw == null || raw.isBlank()) return new LinkedHashMap<>();
        try { return mapper.readValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {}); }
        catch (Exception e) { return new LinkedHashMap<>(); }
    }

    private Object readJson(String key) {
        String raw = settings.findById(key).map(AppSetting::getValue).orElse("[]");
        if (raw == null || raw.isBlank()) return List.of();
        try { return mapper.readValue(raw, Object.class); } catch (Exception e) { return List.of(); }
    }

    private void writeJson(String key, Object value) {
        AppSetting s = settings.findById(key).orElseGet(() -> {
            AppSetting n = new AppSetting();
            n.setKey(key);
            return n;
        });
        try {
            s.setValue(mapper.writeValueAsString(value));
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid email configuration");
        }
        s.setUpdatedAt(OffsetDateTime.now());
        s.setUpdatedBy(currentUsernameOrSystem());
        settings.save(s);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> castMap(Map<?, ?> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        m.forEach((k, v) -> out.put(String.valueOf(k), v));
        return out;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> mapList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().filter(x -> x instanceof Map).map(x -> (Map<String, Object>) x).collect(Collectors.toList());
        }
        return List.of();
    }

    private List<String> stringList(Object value) {
        if (value instanceof List<?> list) return list.stream().map(String::valueOf).toList();
        if (value instanceof String s && !s.isBlank()) return Arrays.stream(s.split(",")).map(String::trim).filter(x -> !x.isEmpty()).toList();
        return List.of();
    }

    private String mailto(EmailOutbox o) {
        String to = encode(str(o.getToAddress()));
        String subject = encode(str(o.getSubject()));
        String cc = encode(str(o.getCc()));
        String bcc = encode(str(o.getBcc()));
        StringBuilder url = new StringBuilder("mailto:").append(to).append("?subject=").append(subject);
        if (!cc.isBlank()) url.append("&cc=").append(cc);
        if (!bcc.isBlank()) url.append("&bcc=").append(bcc);
        return url.toString();
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String csv(String s) {
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    private static boolean bool(Object o, boolean fallback) {
        if (o == null) return fallback;
        if (o instanceof Boolean b) return b;
        return Boolean.parseBoolean(String.valueOf(o));
    }

    private static Long longValue(Object o) {
        if (o == null || String.valueOf(o).isBlank()) return null;
        try { return Long.valueOf(String.valueOf(o)); } catch (NumberFormatException e) { return null; }
    }

    /**
     * Triggers configured email rules for a business action. Safe context values only (no secrets/passwords/tokens).
     */
    @Transactional
    public void triggerAction(String actionKey, Map<String, String> context) {
        String key = str(actionKey).trim();
        if (key.isEmpty()) return;
        Map<String, Object> cfg = readMap(SETTINGS_KEY);
        if (!Boolean.TRUE.equals(cfg.get("enabled"))) {
            log.info("Email notifications disabled; skipping actionKey={}", key);
            return;
        }

        List<EmailConfiguration> rules = configurations.findByActionKeyIgnoreCaseOrderByUpdatedAtDescIdDesc(key)
                .stream().filter(r -> Boolean.TRUE.equals(r.getActive())).toList();
        if (rules.isEmpty()) {
            log.info("No active email rule found: actionKey={}", key);
            return;
        }
        log.info("Email rule(s) found: actionKey={}, count={}", key, rules.size());

        Map<String, String> safe = context == null ? Map.of() : new LinkedHashMap<>(context);
        // Never allow secrets to be templated into outbound emails/history.
        safe.keySet().removeIf(k -> k != null && k.toLowerCase(Locale.ROOT).contains("password"));
        safe.keySet().removeIf(k -> k != null && k.toLowerCase(Locale.ROOT).contains("token"));
        safe.keySet().removeIf(k -> k != null && k.toLowerCase(Locale.ROOT).contains("secret"));

        for (EmailConfiguration rule : rules) {
            try {
                String to = resolveRecipients(rule.getRecipientsTo(), safe, "To");
                String cc = resolveRecipients(rule.getRecipientsCc(), safe, "CC");
                String bcc = resolveRecipients(rule.getRecipientsBcc(), safe, "BCC");
                if (to.isBlank()) {
                    log.warn("Skipping email rule id={} actionKey={} because no To recipient resolved", rule.getId(), key);
                    continue;
                }
                String subject = applyTemplate(rule.getSubject(), safe);
                String body = applyTemplate(rule.getBody(), safe);
                String type = normalizeType(rule.getEmailType());
                String reportName = "EMAIL_WITH_REPORT".equals(type) ? str(rule.getReportName()) : null;
                String reportFormat = "EMAIL_WITH_REPORT".equals(type) ? str(rule.getReportFormat()) : null;

                EmailRequest emailRequest = new EmailRequest(
                        to, cc, bcc,
                        subject.isBlank() ? actionLabel(key) : subject,
                        body,
                        key,
                        safe.getOrDefault("referenceId", safe.getOrDefault("userId", null)),
                        reportName,
                        reportFormat,
                        java.util.List.of(),
                        null);
                EmailOutbox queued = emailService.queueEmail(emailRequest, key, key, rule.getActionLabel() != null ? rule.getActionLabel() : actionLabel(key), currentUsernameOrSystem());
                log.info("Email notification queued: outboxId={}, actionKey={}, userId={}", queued.getId(), key, safe.getOrDefault("userId", ""));
            } catch (Exception e) {
                // Record failure as outbox history for visibility; do not leak secrets.
                log.error("Failed to queue email for actionKey={}, ruleId={}: {}", key, rule.getId(), e.getMessage());
                try {
                    EmailOutbox failed = new EmailOutbox();
                    failed.setAt(OffsetDateTime.now());
                    failed.setUpdatedAt(OffsetDateTime.now());
                    failed.setEvent(key);
                    failed.setActionKey(key);
                    failed.setActionLabel(rule.getActionLabel() != null ? rule.getActionLabel() : actionLabel(key));
                    failed.setToAddress(safeTemplateForStorage(rule.getRecipientsTo()));
                    failed.setCc(safeTemplateForStorage(rule.getRecipientsCc()));
                    failed.setBcc(safeTemplateForStorage(rule.getRecipientsBcc()));
                    failed.setNotificationType(normalizeType(rule.getEmailType()));
                    failed.setSubject(applyTemplate(rule.getSubject(), safe));
                    failed.setBody(applyTemplate(rule.getBody(), safe));
                    failed.setStatus("FAILED");
                    failed.setErrorMessage(e.getMessage() == null ? "Email trigger failed" : e.getMessage());
                    failed.setByUser(currentUsernameOrSystem());
                    outbox.save(failed);
                } catch (Exception ignore) {
                    // best effort
                }
            }
        }
    }

    private String resolveRecipients(String raw, Map<String, String> context, String field) {
        String resolved = applyTemplate(raw, context);
        if (resolved == null || resolved.isBlank()) return "";
        List<String> emails = new ArrayList<>();
        for (String piece : resolved.split("[,;\\n]")) {
            String email = piece == null ? "" : piece.trim();
            if (email.isEmpty()) continue;
            // Unresolved known recipient placeholders mean "no value in this context" (e.g. missing user email).
            if (isRecipientPlaceholder(email)) continue;
            if (!EMAIL.matcher(email).matches()) {
                throw new IllegalArgumentException("Invalid " + field + " email address: " + email);
            }
            if (!emails.contains(email)) emails.add(email);
        }
        return String.join(", ", emails);
    }

    private boolean isRecipientPlaceholder(String value) {
        String v = str(value);
        return v.equals("${user.email}") || v.equals("{{user.email}}") || v.equals("${userEmail}") || v.equals("{{userEmail}}")
                || v.equals("${user.name}") || v.equals("{{user.name}}")
                || v.equals("${user.username}") || v.equals("{{user.username}}")
                || v.equals("${user.id}") || v.equals("{{user.id}}");
    }

    private String recipientPlaceholderKey(String value) {
        String v = str(value);
        if (v.contains("user.email") || v.contains("userEmail")) return "user.email";
        if (v.contains("user.name") || v.contains("userName")) return "user.name";
        if (v.contains("user.username") || v.contains("username")) return "user.username";
        if (v.contains("user.id") || v.contains("userId")) return "user.id";
        return "";
    }

    private String applyTemplate(String template, Map<String, String> context) {
        if (template == null) return "";
        String out = template;
        if (context != null) {
            for (Map.Entry<String, String> e : context.entrySet()) {
                String key = e.getKey();
                if (key == null || key.isBlank()) continue;
                String value = e.getValue() == null ? "" : e.getValue();
                out = out.replace("${" + key + "}", value);
                out = out.replace("{{" + key + "}}", value);
            }
        }
        // Never emit secrets/placeholders for secrets.
        out = out.replace("${user.password}", "");
        out = out.replace("{{user.password}}", "");
        out = out.replace("${password}", "");
        out = out.replace("{{password}}", "");
        // Unresolved known safe user placeholders become empty strings.
        for (String k : List.of("user.name", "user.username", "user.email", "user.id", "userName", "userEmail", "username", "userId", "role", "date", "setPasswordLink", "set_password_link", "passwordSetupLink")) {
            out = out.replace("${" + k + "}", "");
            out = out.replace("{{" + k + "}}", "");
        }
        return out;
    }

    private String safeTemplateForStorage(String raw) {
        if (raw == null) return "";
        // Store original template only (no secrets should exist in templates).
        return raw;
    }

    private static String trimToNull(String v) {
        if (v == null) return null;
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }

    private String currentUsernameOrSystem() { return current.username().orElse("system"); }
}
