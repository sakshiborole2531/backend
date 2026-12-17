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
    private static final String COMPANY_SIGNATURE_NAME = "Unichem Laboratories Ltd.";
    private static final String COMPANY_SIGNATURE_ADDRESS = "47, Kandivali Industrial Estate, Opp. Ganesh Hotel,<br>Kandivali West, Mumbai &#8211; 400 067, Maharashtra, India";
    private static final String COMPANY_SIGNATURE_WEBSITE = "https://unichemlabs.com";
    private static final String COMPANY_SIGNATURE_WEBSITE_LABEL = "www.unichemlabs.com";

    private final AppSettingRepository settings;
    private final EmailConfigurationRepository configurations;
    private final EmailOutboxRepository outbox;
    private final EmailService emailService;
    private final CurrentUserService current;
    private final ObjectMapper mapper;
    private final String fromEmail;
    private final com.unichem.inventory.repo.AppUserRepository users;

    public ActionEmailService(AppSettingRepository settings, EmailConfigurationRepository configurations,
                              EmailOutboxRepository outbox, EmailService emailService, CurrentUserService current, ObjectMapper mapper,
                              @Value("${app.mail.from:sojal.gupta@unichemlabs.com}") String fromEmail,
                              com.unichem.inventory.repo.AppUserRepository users) {
        this.settings = settings;
        this.configurations = configurations;
        this.outbox = outbox;
        this.emailService = emailService;
        this.current = current;
        this.mapper = mapper;
        this.fromEmail = fromEmail;
        this.users = users;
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
        // Body may be blank; backend appends the standard Unichem signature automatically.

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
        if (subject.isBlank()) subject = "Test email - " + actionLabel;
        else if (!subject.toLowerCase(Locale.ROOT).startsWith("test")) subject = "Test - " + subject;
        String text = str(rule.get("body"));
        if (text.isBlank()) {
            text = "This is a test email from the Unichem Inventory email notification service.";
        } else {
            text = "This is a test email. No business action was triggered.\n\n" + text;
        }

        // Resolve dynamic variables from the authenticated/current user (no hard-coded user data).
        Map<String, String> ctx = buildTemplateContext(Map.of());
        subject = replaceUnresolvedPlaceholders(applyTemplate(subject, ctx), "subject");
        text = replaceUnresolvedPlaceholders(applyTemplate(text, ctx), "body");
        text = renderEmailBodyHtml(text, ctx);
        log.debug("FINAL EMAIL HTML BEFORE QUEUE (test): unresolvedPlaceholders={}, length={}", (text.contains("${") || text.contains("{{")), text.length());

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
    /**
     * Triggers configured email rules for a business action. Safe context values only (no secrets/passwords/tokens).
     *
     * <p>Deliberately NOT @Transactional: EmailService.queueEmail must persist+commit the
     * outbox row (repository transaction) BEFORE publishing to RabbitMQ, otherwise the
     * consumer can receive the message before the outbox row is visible/committed.
     * Repository reads/writes here each run in their own repository transaction.</p>
     */
    public void triggerAction(String actionKey, Map<String, String> context) {
        String key = str(actionKey).trim();
        if (key.isEmpty()) return;
        Map<String, Object> cfg = readMap(SETTINGS_KEY);
        if (!Boolean.TRUE.equals(cfg.get("enabled"))) {
            log.info("Email notifications disabled; skipping actionKey={}", key);
            return;
        }

        String actionRef = context == null ? "" : str(context.getOrDefault("action.id", context.getOrDefault("actionId", "")));
        log.info("Looking for email notification rule: {}, actionId={}", key, actionRef);
        // Deterministic selection: exactly ONE (latest active) rule per business event,
        // even if several active configurations share the same actionKey.
        Optional<EmailConfiguration> selected = configurations.findFirstByActionKeyIgnoreCaseAndActiveTrueOrderByUpdatedAtDescIdDesc(key);
        if (selected.isEmpty()) {
            log.warn("Email notification rule not found or disabled; no active rule for actionKey={}, actionId={}", key, actionRef);
            return;
        }
        EmailConfiguration rule = selected.get();
        log.info("Selected email notification rule id={} for action={}, actionKey={}", rule.getId(), actionRef, key);

        Map<String, String> safe = buildTemplateContext(context);

        // If the configured template does not already show the (dynamic) stage, prepend a
        // standard Action Details block built from the persisted action values so the mail
        // always contains the action information without requiring template edits.
        boolean prependActionDetails = "action.assigned".equalsIgnoreCase(key) && !containsStagePlaceholder(rule.getBody());

        {
            try {
                String to = resolveRecipients(rule.getRecipientsTo(), safe, "To");
                String cc = resolveRecipients(rule.getRecipientsCc(), safe, "CC");
                String bcc = resolveRecipients(rule.getRecipientsBcc(), safe, "BCC");
                if (to.isBlank()) {
                    log.warn("Skipping email rule id={} actionKey={} because no To recipient resolved", rule.getId(), key);
                    return;
                }
                String subject = replaceUnresolvedPlaceholders(applyTemplate(rule.getSubject(), safe), "subject");
                String body = replaceUnresolvedPlaceholders(applyTemplate(rule.getBody(), safe), "body");
                if (prependActionDetails) {
                    body = buildActionDetailsHtml(safe) + body;
                    log.info("Rule body has no stage placeholder; prepended dynamic Action Details: actionId={}", actionRef);
                }
                body = renderEmailBodyHtml(body, safe);
                String type = normalizeType(rule.getEmailType());
                String reportName = "EMAIL_WITH_REPORT".equals(type) ? str(rule.getReportName()) : null;
                String reportFormat = "EMAIL_WITH_REPORT".equals(type) ? str(rule.getReportFormat()) : null;

                EmailRequest emailRequest = new EmailRequest(
                        to, cc, bcc,
                        subject.isBlank() ? actionLabel(key) : subject,
                        body,
                        key,
                        actionRef != null && !actionRef.isBlank() ? actionRef : safe.getOrDefault("referenceId", safe.getOrDefault("userId", null)),
                        reportName,
                        reportFormat,
                        java.util.List.of(),
                        null);
                log.info("Creating email outbox in new transaction: actionId={}", actionRef);
                EmailOutbox queued = emailService.queueEmail(emailRequest, key, key, rule.getActionLabel() != null ? rule.getActionLabel() : actionLabel(key), currentUsernameOrSystem());
                log.info("Email outbox created: outboxId={}, actionId={}, ruleId={}", queued.getId(), actionRef, rule.getId());
                log.info("Notification queued for action: {}, outboxId={}, actionKey={}, ruleId={}", actionRef, queued.getId(), key, rule.getId());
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
                    failed.setSubject(replaceUnresolvedPlaceholders(applyTemplate(rule.getSubject(), safe), "subject"));
                    String failedBody = replaceUnresolvedPlaceholders(applyTemplate(rule.getBody(), safe), "body");
                    if (prependActionDetails) failedBody = buildActionDetailsHtml(safe) + failedBody;
                    failed.setBody(renderEmailBodyHtml(failedBody, safe));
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

    private boolean containsStagePlaceholder(String template) {
        if (template == null) return false;
        String t = template.toLowerCase(Locale.ROOT);
        return t.contains("${action.stage") || t.contains("{{action.stage") || t.contains("${stage");
    }

    /**
     * Standard dynamic Action Details block (Outlook-safe inline styles), built only from
     * persisted action values already present in the trigger context. Blank rows are omitted.
     */
    private String buildActionDetailsHtml(Map<String, String> ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("<div style=\"font-family:Arial,Helvetica,sans-serif;font-size:14px;color:#1f2937;\">");
        sb.append("<p style=\"font-size:16px;font-weight:bold;color:#0a2a66;margin:0 0 8px 0;\">ACTION ASSIGNED</p>");
        appendDetail(sb, ctx, "Material", "action.material");
        appendDetail(sb, ctx, "Material Code", "action.materialCode");
        appendDetail(sb, ctx, "Batch", "action.batch");
        appendDetail(sb, ctx, "Plant", "action.plant");
        appendDetail(sb, ctx, "Value", "action.value");
        sb.append("<p style=\"font-size:14px;font-weight:bold;color:#0a2a66;margin:14px 0 8px 0;\">ACTION DETAILS</p>");
        appendDetail(sb, ctx, "Action ID", "action.id");
        appendDetail(sb, ctx, "Exception", "action.exception");
        appendDetail(sb, ctx, "Action Type", "action.actionType");
        appendDetail(sb, ctx, "Priority", "action.priority");
        appendDetail(sb, ctx, "Responsible Function", "action.responsibleFunction");
        appendDetail(sb, ctx, "Responsible Person", "action.responsiblePerson");
        appendDetail(sb, ctx, "Action Plan", "action.actionPlan");
        appendDetail(sb, ctx, "Target Completion Date", "action.targetCompletionDate");
        String stageMessage = str(ctx.get("action.stageMessage"));
        if (stageMessage.isBlank()) stageMessage = str(ctx.get("action.stage"));
        if (!stageMessage.isBlank()) {
            sb.append("<p style=\"margin:0 0 6px 0;\"><strong>Stage:</strong> ").append(escapeHtml(stageMessage)).append("</p>");
        }
        appendDetail(sb, ctx, "Remarks / Progress", "action.remarks");
        appendDetail(sb, ctx, "Created By", "action.createdBy");
        appendDetail(sb, ctx, "Created Date", "action.createdDate");
        sb.append("<hr style=\"border:none;border-top:1px solid #d1d5db;margin:14px 0;\">");
        sb.append("</div>");
        return sb.toString();
    }

    private void appendDetail(StringBuilder sb, Map<String, String> ctx, String label, String key) {
        String value = str(ctx.get(key));
        if (value.isBlank()) return;
        sb.append("<p style=\"margin:0 0 6px 0;\"><strong>").append(escapeHtml(label)).append(":</strong> ")
                .append(escapeHtml(value)).append("</p>");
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
                || v.equals("${user.id}") || v.equals("{{user.id}}")
                || v.equals("${responsiblePerson.email}") || v.equals("{{responsiblePerson.email}}")
                || v.equals("${owner.email}") || v.equals("{{owner.email}}")
                || v.equals("${recipient.email}") || v.equals("{{recipient.email}}");
    }

    private String recipientPlaceholderKey(String value) {
        String v = str(value);
        if (v.contains("responsiblePerson.email") || v.contains("owner.email") || v.contains("recipient.email")) return "responsiblePerson.email";
        if (v.contains("user.email") || v.contains("userEmail")) return "user.email";
        if (v.contains("user.name") || v.contains("userName")) return "user.name";
        if (v.contains("user.username") || v.contains("username")) return "user.username";
        if (v.contains("user.id") || v.contains("userId")) return "user.id";
        return "";
    }

    private Map<String, String> buildTemplateContext(Map<String, String> context) {
        Map<String, String> safe = context == null ? new LinkedHashMap<>() : new LinkedHashMap<>(context);
        // Never allow secrets to be templated into outbound emails/history.
        safe.keySet().removeIf(k -> k != null && k.toLowerCase(Locale.ROOT).contains("password"));
        safe.keySet().removeIf(k -> k != null && k.toLowerCase(Locale.ROOT).contains("token"));
        safe.keySet().removeIf(k -> k != null && k.toLowerCase(Locale.ROOT).contains("secret"));

        // Resolve signature owner (action creator/current authenticated user) for dynamic signature variables.
        // Do not overwrite existing business context values (e.g. user.created recipient fields).
        SignatureUser signatureUser = resolveSignatureUser(safe);
        safe.putIfAbsent("user.name", signatureUser.name());
        safe.putIfAbsent("user.designation", signatureUser.designation());
        safe.putIfAbsent("signature.designation", signatureUser.designation());
        if (!signatureUser.email().isBlank()) safe.putIfAbsent("user.email", signatureUser.email());
        return safe;

    }

    private String replaceUnresolvedPlaceholders(String text, String fieldName) {
        if (text == null || text.isBlank()) return text == null ? "" : text;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\$\\{([^}]+)\\}|\\{\\{([^}]+)\\}\\}").matcher(text);
        java.util.Set<String> unresolved = new java.util.LinkedHashSet<>();
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String key = m.group(1) != null ? m.group(1).trim() : str(m.group(2)).trim();
            if (!key.isEmpty()) unresolved.add(key);
            m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(""));
        }
        m.appendTail(sb);
        if (!unresolved.isEmpty()) {
            log.warn("Unresolved email template placeholder(s) in {} replaced with empty value: {}", fieldName, unresolved);
        }
        return sb.toString();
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
        // Unresolved known safe user/placeholders become empty strings (never leak unresolved tokens).
        for (String k : List.of("user.name", "user.username", "user.email", "user.id", "userName", "userEmail", "username", "userId", "role", "date", "setPasswordLink", "set_password_link", "passwordSetupLink",
                "user.designation", "designation", "owner.email", "responsiblePerson.email", "recipient.email")) {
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

    /**
     * Renders final email body as Outlook-safe HTML and appends the standard Unichem signature once.
     * Signature owner is resolved from existing authenticated/action-creator user context.
     */
    private String renderEmailBodyHtml(String body, Map<String, String> context) {
        String safeBody = body == null ? "" : body;
        String bodyHtml = toHtmlBody(safeBody);
        if (containsSignature(safeBody)) {
            return wrapHtml(bodyHtml);
        }
        return wrapHtml(bodyHtml + buildSignatureHtml(context));
    }

    private boolean containsSignature(String body) {
        if (body == null) return false;
        String lower = body.toLowerCase(Locale.ROOT);
        return lower.contains("best regards") || lower.contains("unichem laboratories ltd");
    }

    private String wrapHtml(String inner) {
        return "<!DOCTYPE html><html><head><meta charset=\"UTF-8\"></head>"
                + "<body style=\"margin:0;padding:0;font-family:Arial,Helvetica,sans-serif;font-size:14px;line-height:1.5;color:#1f2937;\">"
                + inner + "</body></html>";
    }

    private String toHtmlBody(String body) {
        String v = body == null ? "" : body.trim();
        if (v.isEmpty()) return "";
        if (looksLikeHtml(v)) return v;
        return "<div style=\"margin:0 0 16px 0;white-space:pre-line;\">" + escapeHtml(v) + "</div>";
    }

    private boolean looksLikeHtml(String value) {
        if (value == null) return false;
        String v = value.trim().toLowerCase(Locale.ROOT);
        return v.contains("<html") || v.contains("<body") || v.contains("<div") || v.contains("<p")
                || v.contains("<br") || v.contains("<table") || v.contains("<span") || v.contains("<strong")
                || v.contains("<a ");
    }

    private String buildSignatureHtml(Map<String, String> context) {
        SignatureUser user = resolveSignatureUser(context);
        StringBuilder sb = new StringBuilder();
        sb.append("<div style=\"font-family: Arial, Helvetica, sans-serif; font-size: 14px; line-height: 1.5; color: #222222;\">");

        sb.append("<p style=\"margin: 0 0 14px 0; font-family: Arial, Helvetica, sans-serif; font-size: 14px; color: #222222; font-weight: bold;\">Best Regards,</p>");

        sb.append("<p style=\"margin: 0 0 14px 0; font-family: Arial, Helvetica, sans-serif; font-size: 14px; color: #222222;\">");
        if (!user.name().isBlank()) {
            sb.append("<strong style=\"font-size: 16px;\">").append(escapeHtml(user.name())).append("</strong><br>");
        }
        if (!user.designation().isBlank()) {
            sb.append(escapeHtml(user.designation())).append("<br>");
        }
        if (!user.email().isBlank()) {
            String email = escapeHtml(user.email().trim());
            sb.append("Email: <a href=\"mailto:").append(email).append("\" style=\"color: #0563C1; text-decoration: underline;\">")
                    .append(email).append("</a>");
        }
        sb.append("</p>");

        sb.append("<p style=\"margin: 0 0 10px 0; font-size: 20px; font-weight: bold; letter-spacing: 1px; color: #17365D;\">UNICHEM</p>");
        sb.append("<p style=\"margin: 0 0 5px 0; font-family: Arial, Helvetica, sans-serif; font-size: 14px; color: #222222;\"><strong>")
                .append(escapeHtml(COMPANY_SIGNATURE_NAME)).append("</strong></p>");
        sb.append("<p style=\"margin: 0 0 5px 0; font-family: Arial, Helvetica, sans-serif; font-size: 14px; color: #222222;\">")
                .append(COMPANY_SIGNATURE_ADDRESS).append("</p>");
        sb.append("<p style=\"margin: 0; font-family: Arial, Helvetica, sans-serif; font-size: 14px;\">")
                .append("<a href=\"https://www.unichemlabs.com\" style=\"color: #0563C1; text-decoration: underline;\">")
                .append("www.unichemlabs.com").append("</a></p>");
        sb.append("</div>");
        return sb.toString();
    }

    /**
     * Resolves signature owner (sender) from context/user records.
     * Priority: explicit signature context keys, then action creator/assigned-by/current authenticated user.
     * Responsible Person is treated as recipient in action flows and is not used as signature owner.
     */
    private SignatureUser resolveSignatureUser(Map<String, String> context) {
        Map<String, String> ctx = context == null ? Map.of() : context;
        String name = firstNonBlank(ctx,
                "signature.name", "sender.name", "actor.name", "createdByName", "action.createdByName", "assignedByName");
        String designation = firstNonBlank(ctx,
                "signature.designation", "sender.designation", "actor.designation", "createdByDesignation", "action.createdByDesignation");
        String phone = firstNonBlank(ctx,
                "signature.phone", "sender.phone", "actor.phone", "createdByPhone", "action.createdByPhone");
        String email = firstNonBlank(ctx,
                "signature.email", "sender.email", "actor.email", "createdByEmail", "action.createdByEmail");

        com.unichem.inventory.domain.AppUser user = null;
        String username = firstNonBlank(ctx,
                "signature.username", "sender.username", "actor.username", "createdBy", "action.createdBy", "assignedBy", "username");
        if (!username.isBlank()) {
            user = users.findByUsernameIgnoreCase(username).orElse(null);
        }
        if (user == null && email != null && !email.isBlank()) {
            // best-effort: find by username/email login lookup behavior via repository
            user = users.findLogin(email).orElse(null);
        }
        if (user == null) {
            String currentUsername = current.username().orElse("");
            if (!currentUsername.isBlank()) {
                user = users.findByUsernameIgnoreCase(currentUsername).orElse(null);
            }
        }

        if (user != null) {
            if (name.isBlank()) name = str(user.getName());
            if (designation.isBlank()) designation = str(user.getDesignation());
            if (phone.isBlank()) phone = str(user.getPhone());
            if (email.isBlank()) email = str(user.getEmail());
            if (name.isBlank()) name = str(user.getUsername());
        }

        if (name.isBlank()) name = firstNonBlank(ctx, "user.name", "userName");
        if (email.isBlank()) email = firstNonBlank(ctx, "user.email", "userEmail");
        if (name.isBlank()) name = current.username().orElse("");
        if (designation.isBlank() && !name.isBlank() && !current.username().orElse("").isBlank() && name.equals(current.username().orElse(""))) {
            designation = ""; // avoid showing username as designation
        }

        // Never emit null/undefined; omit missing optional fields.
        return new SignatureUser(clean(name), clean(designation), clean(phone), clean(email));
    }

    private String firstNonBlank(Map<String, String> ctx, String... keys) {
        if (ctx == null || keys == null) return "";
        for (String k : keys) {
            if (k == null) continue;
            String v = ctx.get(k);
            if (v != null && !v.trim().isEmpty() && !"null".equalsIgnoreCase(v.trim()) && !"undefined".equalsIgnoreCase(v.trim())) {
                return v.trim();
            }
        }
        return "";
    }

    private String clean(String value) {
        String v = str(value).trim();
        if (v.isEmpty() || "null".equalsIgnoreCase(v) || "undefined".equalsIgnoreCase(v)) return "";
        return v;
    }

    private String escapeHtml(String value) {
        if (value == null || value.isEmpty()) return "";
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private record SignatureUser(String name, String designation, String phone, String email) {}

    private static String trimToNull(String v) {
        if (v == null) return null;
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }

    private String currentUsernameOrSystem() { return current.username().orElse("system"); }
}


