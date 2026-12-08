package com.unichem.inventory.dto;

import java.util.List;

/**
 * Generic, reusable email notification request used by the action-driven email pipeline.
 *
 * <p>Binary report data never travels through RabbitMQ. When an attachment is required the
 * backend generates (or stages) the file first and only carries the attachment metadata
 * (fileName, filePath, contentType) through the queue. The {@code outboxId} correlates the
 * queued message with its persisted email history row.</p>
 */
public record EmailRequest(
        String to,
        String cc,
        String bcc,
        String subject,
        String body,
        String action,
        String referenceId,
        String reportKey,
        String reportFormat,
        List<EmailAttachment> attachments,
        Long outboxId) {

    public EmailRequest {
        if (attachments == null) {
            attachments = List.of();
        }
    }

    public record EmailAttachment(String fileName, String filePath, String contentType) {}
}
