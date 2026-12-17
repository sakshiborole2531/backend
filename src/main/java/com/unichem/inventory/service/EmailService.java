package com.unichem.inventory.service;

import com.unichem.inventory.domain.EmailOutbox;
import com.unichem.inventory.dto.EmailRequest;
import com.unichem.inventory.dto.Dtos.ReportFilterRequest;
import com.unichem.inventory.repo.EmailOutboxRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.mail.javamail.MimeMessagePreparator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Generic email infrastructure gateway.
 *
 * <p>Flow: REST/business layer Ã¢â€ â€™ {@link #queueEmail(EmailRequest, String, String, String, String)}
 * (validate + stage optional report attachment + persist QUEUED outbox row + publish to RabbitMQ)
 * Ã¢â€ â€™ {@link EmailConsumer} (PROCESSING Ã¢â€ â€™ send via JavaMailSender/MimeMessageHelper Ã¢â€ â€™ SENT) Ã¢â€ â€™
 * Microsoft 365 SMTP. Failures move the outbox row to RETRYING and, after the retry limit, to FAILED.</p>
 */
@Service
public class EmailService {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(EmailService.class);

    public static final String EXCHANGE = "inventory.email.exchange";
    public static final String QUEUE = "inventory.email.queue";
    public static final String ROUTING_KEY = "inventory.email.send";
    public static final String STATUS_QUEUED = "QUEUED";
    public static final String STATUS_PROCESSING = "PROCESSING";
    public static final String STATUS_SENT = "SENT";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_RETRYING = "RETRYING";
    public static final int MAX_RETRY_COUNT = 3;

    public static final String TYPE_NOTIFICATION = "NOTIFICATION";
    public static final String TYPE_REPORT = "REPORT";
    public static final String TYPE_EMAIL_WITH_REPORT = "EMAIL_WITH_REPORT";

    private static final Pattern EMAIL = Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");
    private static final Path ATTACHMENT_DIR = Paths.get(System.getProperty("java.io.tmpdir"), "unichem-email-attachments");

    private final EmailProducer emailProducer;
    private final JavaMailSender javaMailSender;
    private final EmailOutboxRepository outboxRepository;
    private final ReportService reportService;
    private final ExportService exportService;
    private final String fromEmail;

    public EmailService(EmailProducer emailProducer, JavaMailSender javaMailSender,
                       EmailOutboxRepository outboxRepository, ReportService reportService, ExportService exportService,
                       @Value("${app.mail.from:sojal.gupta@unichemlabs.com}") String fromEmail) {
        this.emailProducer = emailProducer;
        this.javaMailSender = javaMailSender;
        this.outboxRepository = outboxRepository;
        this.reportService = reportService;
        this.exportService = exportService;
        this.fromEmail = fromEmail;
    }

    /**
     * Validates the email, stages the optional report attachment when an email + report is
     * requested, persists the outbox history row with status QUEUED and publishes the job to the
     * backend email queue. The actual delivery happens asynchronously in {@link EmailConsumer}.
     *
     * <p>REQUIRES_NEW: this is the post-commit email boundary (e.g. triggered from an
     * Action transaction's afterCommit callback, where the original Hibernate session is
     * already completed and would fail with "no transaction is in progress"). A fresh
     * transaction persists the outbox row, commits, and only then publishes to RabbitMQ
     * (via after-commit synchronization), so the consumer always loads a committed row
     * by the correlation id carried in the payload.</p>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public EmailOutbox queueEmail(EmailRequest request, String event, String actionKey, String actionLabel, String byUser) {
        String to = normalizeTo(request == null ? null : request.to());
        if (to == null || to.isBlank()) {
            throw new IllegalArgumentException("Email recipient (to) is required");
        }
        validateEmails(to, "To");

        String subject = str(request == null ? null : request.subject());
        if (subject == null || subject.isBlank()) {
            subject = "Unichem Inventory notification";
        }
        String body = str(request == null ? null : request.body());
        String emailType = resolveType(request == null ? null : request.reportKey(), request == null ? null : request.reportFormat());

        String attachmentName = null;
        String attachmentFormat = null;
        String attachmentPath = null;
        String contentType = null;
        if (TYPE_EMAIL_WITH_REPORT.equals(emailType)) {
            String reportKey = str(request.reportKey());
            String format = str(request.reportFormat()).isBlank() ? "PDF" : str(request.reportFormat()).trim().toUpperCase(Locale.ROOT);
            // Generate/stage report before queue publish. If generation fails, caller gets error and row is not marked SENT.
            byte[] bytes = generateReport(reportKey, format);
            boolean xlsx = "EXCEL".equals(format) || "XLSX".equals(format);
            attachmentName = reportKey + (xlsx ? ".xlsx" : ".pdf");
            attachmentFormat = xlsx ? "EXCEL" : "PDF";
            contentType = xlsx
                    ? "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                    : "application/pdf";
            attachmentPath = writeAttachment(bytes, attachmentName);
        }

        EmailOutbox row = new EmailOutbox();
        row.setAt(OffsetDateTime.now());
        row.setUpdatedAt(OffsetDateTime.now());
        row.setEvent(str(actionKey));
        row.setActionKey(str(actionKey));
        row.setActionLabel(str(actionLabel));
        row.setToAddress(to);
        row.setCc(str(request == null ? null : request.cc()));
        row.setBcc(str(request == null ? null : request.bcc()));
        row.setNotificationType(emailType);
        row.setAttachmentName(attachmentName);
        row.setAttachmentFormat(attachmentFormat);
        row.setSubject(subject);
        row.setBody(body);
        row.setStatus(STATUS_QUEUED);
        row.setRetryCount(0);
        row.setByUser(byUser);
        row.setMailto(mailto(row));
        row.setAttachmentPath(attachmentPath);
        // Flush so the IDENTITY id is generated and the row is inserted before publishing:
        // the RabbitMQ message must never be published without a valid persisted outbox id.
        EmailOutbox saved = outboxRepository.saveAndFlush(row);
        if (saved == null || saved.getId() == null) {
            throw new IllegalStateException("Email outbox was not persisted with an id; refusing to publish email without correlation id");
        }

        EmailRequest payload = new EmailRequest(
                to,
                str(request == null ? null : request.cc()),
                str(request == null ? null : request.bcc()),
                subject,
                body,
                actionKey,
                request == null ? null : request.referenceId(),
                request == null ? null : request.reportKey(),
                request == null ? null : request.reportFormat(),
                request == null ? null : request.attachments(),
                saved.getId());

        // Publish only AFTER this transaction commits, so EmailConsumer can load the
        // persisted outbox row by the correlation id in the payload. When no transaction
        // synchronization is active (e.g. direct unit-test calls), publish immediately.
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publishPayload(payload, saved, actionKey, actionLabel, false);
                }
            });
            log.info("Email outbox created: outboxId={}, actionKey={}, actionId={}", saved.getId(), str(actionKey), payload.referenceId());
        } else {
            publishPayload(payload, saved, actionKey, actionLabel, true);
        }
        return saved;
    }

    private void publishPayload(EmailRequest payload, EmailOutbox saved, String actionKey, String actionLabel, boolean rethrowOnFailure) {
        try {
            log.info("action.assigned".equalsIgnoreCase(str(actionKey))
                    ? "Publishing Action Assigned email: outboxId={}, actionId={}"
                    : "Publishing email: outboxId={}, actionId={}", payload.outboxId(), payload.referenceId());
            log.info("Publishing email message. outboxId={}", payload.outboxId());
            emailProducer.publish(payload);
            log.info("Email outbox created and published to RabbitMQ: outboxId={}, actionKey={}, actionLabel={}", saved.getId(), str(actionKey), str(actionLabel));
        } catch (Exception e) {
            log.error("Failed to publish email to RabbitMQ: outboxId={}, actionKey={}: {}", payload.outboxId(), str(actionKey), e.getMessage());
            try {
                saved.setStatus(STATUS_FAILED);
                saved.setErrorMessage("Failed to publish email to queue: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
                saved.setUpdatedAt(OffsetDateTime.now());
                outboxRepository.save(saved);
            } catch (Exception markEx) {
                log.warn("Could not mark outbox FAILED after publish failure: outboxId={}: {}", payload.outboxId(), markEx.getMessage());
            }
            if (rethrowOnFailure) {
                throw e instanceof RuntimeException re ? re : new IllegalStateException(e);
            }
        }
    }

    /**
     * Sends the email through the configured JavaMailSender (Microsoft 365 SMTP via Spring Mail).
     * On success the linked outbox history row is marked SENT and stamped with sent_at.
     */
    public void send(EmailRequest request, EmailOutbox row) throws Exception {
        byte[] attachmentBytes = resolveAttachmentBytes(request, row);
        String attachmentFileName = row == null ? null : row.getAttachmentName();
        if (attachmentBytes != null && attachmentBytes.length > 0 && attachmentFileName == null) {
            attachmentFileName = defaultAttachmentName(request);
        }
        String contentType = row == null ? null : row.getAttachmentFormat();
        if (contentType == null) {
            contentType = defaultContentType(request, attachmentFileName);
        }

        final byte[] attachmentBytesFinal = attachmentBytes;
        final String attachmentFileNameFinal = attachmentFileName;
        final String contentTypeFinal = contentType;

        MimeMessagePreparator preparator = mimeMessage -> {
            boolean multipart = attachmentBytesFinal != null && attachmentBytesFinal.length > 0;
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, multipart, "UTF-8");
            helper.setFrom(fromEmail);
            List<String> toList = splitEmails(request == null ? null : request.to());
            helper.setTo(toList.toArray(new String[0]));
            String cc = str(request == null ? null : request.cc());
            if (cc != null && !cc.isBlank()) {
                helper.setCc(splitEmails(cc).toArray(new String[0]));
            }
            String bcc = str(request == null ? null : request.bcc());
            if (bcc != null && !bcc.isBlank()) {
                helper.setBcc(splitEmails(bcc).toArray(new String[0]));
            }
            helper.setSubject(str(request == null ? null : request.subject()));
            String body = str(request == null ? null : request.body());
            // Defensive: never send unresolved phone placeholder in generated signature.
            body = body.replace("${user.phone}", "").replace("{{user.phone}}", "");
            if (body.contains("Tel:")) {
                // keep SMTP/Rabbit flow unchanged; log only a warning marker
                org.slf4j.LoggerFactory.getLogger(EmailService.class).warn("Outgoing email body still contains Tel: marker (outboxId={})", row == null ? null : row.getId());
            }
            boolean html = looksLikeHtml(body);
            helper.setText(body, html);
            if (multipart) {
                String name = attachmentFileNameFinal == null ? "report" + defaultExtension(contentTypeFinal) : attachmentFileNameFinal;
                helper.addAttachment(name, new ByteArrayResource(attachmentBytesFinal), contentTypeFinal);
            }
        };
        javaMailSender.send(preparator);

        if (row != null) {
            row.setStatus(STATUS_SENT);
            row.setSentAt(OffsetDateTime.now());
            row.setErrorMessage(null);
            row.setUpdatedAt(OffsetDateTime.now());
            outboxRepository.save(row);
        }
    }

    // ------------------------------------------------------------------ //
    // Internals: validation, typing, reports, attachments
    // ------------------------------------------------------------------ //

    private String normalizeTo(String raw) {
        if (raw == null) return "";
        List<String> emails = new ArrayList<>();
        for (String piece : raw.split("[,;\\n]")) {
            String email = piece == null ? "" : piece.trim();
            if (email.isEmpty()) continue;
            if (!EMAIL.matcher(email).matches()) {
                throw new IllegalArgumentException("Invalid email address: " + email);
            }
            if (!emails.contains(email)) emails.add(email);
        }
        return String.join(", ", emails);
    }

    private void validateEmails(String value, String field) {
        for (String piece : value.split("[,;\\n]")) {
            String email = piece == null ? "" : piece.trim();
            if (email.isEmpty()) continue;
            if (!EMAIL.matcher(email).matches()) {
                throw new IllegalArgumentException("Invalid " + field + " email address: " + email);
            }
        }
    }

    private String resolveType(String reportKey, String reportFormat) {
        String format = str(reportFormat).trim().toUpperCase(Locale.ROOT);
        boolean report = reportKey != null && !reportKey.isBlank()
                && ("EMAIL_WITH_REPORT".equals(format) || "REPORT".equals(format) || "PDF".equals(format) || "EXCEL".equals(format) || "XLSX".equals(format));
        if (report) return TYPE_EMAIL_WITH_REPORT;
        return TYPE_NOTIFICATION;
    }

    private byte[] generateReport(String reportKey, String format) {
        if ("EXCEL".equals(format) || "XLSX".equals(format)) {
            return exportService.inventory(new InventoryService.Filter(
                    null, null, null, null, null, null, null, null, null, null));
        }
        ReportFilterRequest filter = new ReportFilterRequest(
                "both", "both", "All", "All",
                null, null, null, null, null, null,
                "all", null, null, null, null, null, null, null, null, 10, null);
        return reportService.generatePdf(filter);
    }

    private String writeAttachment(byte[] bytes, String fileName) {
        try {
            Files.createDirectories(ATTACHMENT_DIR);
            String ext = "PDF".equalsIgnoreCase(str(fileName).substring(str(fileName).lastIndexOf('.'))) ? "pdf" : "xlsx";
            Path target = Files.createTempFile(ATTACHMENT_DIR, "unichem-report-", "." + ext);
            Files.write(target, bytes);
            return target.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Unable to stage email report attachment", e);
        }
    }

    private byte[] resolveAttachmentBytes(EmailRequest request, EmailOutbox row) {
        String path = row == null ? null : row.getAttachmentPath();
        if (path == null || path.isBlank()) {
            path = request == null || request.attachments() == null || request.attachments().isEmpty()
                    ? null : request.attachments().get(0).filePath();
        }
        if (path == null || path.isBlank()) return null;
        Path target = Paths.get(path);
        Path baseDir = ATTACHMENT_DIR.toAbsolutePath().normalize();
        if (!target.normalize().startsWith(baseDir)) {
            throw new IllegalArgumentException("Email attachment path is outside the backend attachment directory");
        }
        Path file = target.normalize();
        if (!Files.exists(file)) return null;
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new IllegalStateException("Unable to read email attachment", e);
        }
    }

    private String defaultAttachmentName(EmailRequest request) {
        String reportKey = str(request == null ? null : request.reportKey());
        if (reportKey.isBlank()) return "report";
        return reportKey + defaultExtension(defaultContentType(request, reportKey));
    }

    private String defaultContentType(EmailRequest request, String name) {
        String lower = str(name).toLowerCase(Locale.ROOT);
        if (lower.endsWith(".pdf")) return "application/pdf";
        return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    }

    private String defaultExtension(String contentType) {
        String lower = str(contentType).toLowerCase(Locale.ROOT);
        if (lower.contains("pdf")) return "pdf";
        return "xlsx";
    }

    private boolean looksLikeHtml(String value) {
        if (value == null) return false;
        String v = value.trim().toLowerCase(Locale.ROOT);
        if (v.isEmpty()) return false;
        return v.contains("<html") || v.contains("<body") || v.contains("<div") || v.contains("<p")
                || v.contains("<br") || v.contains("<table") || v.contains("<span") || v.contains("<strong")
                || v.contains("<a ");
    }

    private String mailto(EmailOutbox row) {
        String to = encode(str(row.getToAddress()));
        String subject = encode(str(row.getSubject()));
        String cc = encode(str(row.getCc()));
        String bcc = encode(str(row.getBcc()));
        StringBuilder url = new StringBuilder("mailto:").append(to).append("?subject=").append(subject);
        if (!cc.isBlank()) url.append("&cc=").append(cc);
        if (!bcc.isBlank()) url.append("&bcc=").append(bcc);
        return url.toString();
    }

    private String encode(String value) {
        return java.net.URLEncoder.encode(value, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20");
    }

    private List<String> splitEmails(String value) {
        List<String> emails = new ArrayList<>();
        if (value == null) return emails;
        for (String piece : value.split("[,;\\n]")) {
            String email = piece == null ? "" : piece.trim();
            if (email.isEmpty()) continue;
            if (!EMAIL.matcher(email).matches()) continue;
            if (!emails.contains(email)) emails.add(email);
        }
        return emails;
    }

    private String str(String value) {
        return value == null ? "" : value.trim();
    }
}


