package com.unichem.inventory.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;

/** Backend-owned outbox row for email notifications. No frontend fabrication. */
@Entity
@Table(name = "email_outbox")
@Getter
@Setter
@NoArgsConstructor
public class EmailOutbox {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "at", nullable = false)
    private OffsetDateTime at = OffsetDateTime.now();

    @Column(name = "event", length = 120)
    private String event;

    @Column(name = "action_key", length = 160)
    private String actionKey;

    @Column(name = "action_label", length = 200)
    private String actionLabel;

    @Column(name = "to_address", columnDefinition = "text")
    private String toAddress;

    @Column(name = "cc", columnDefinition = "text")
    private String cc;

    @Column(name = "bcc", columnDefinition = "text")
    private String bcc;

    @Column(name = "notification_type", length = 40)
    private String notificationType = "NOTIFICATION_ONLY";

    @Column(name = "attachment_name", length = 255)
    private String attachmentName;

    @Column(name = "attachment_format", length = 20)
    private String attachmentFormat;

    @Column(name = "subject", nullable = false, length = 300)
    private String subject;

    @Column(name = "body", columnDefinition = "text")
    private String body;

    @Column(name = "status", nullable = false, length = 40)
    private String status = "QUEUED";

    @Column(name = "error_message", columnDefinition = "text")
    private String errorMessage;

    @Column(name = "retry_count")
    private Integer retryCount = 0;

    @Column(name = "config_id")
    private Long configId;

    @Column(name = "by_user", length = 120)
    private String byUser;

    @Column(name = "mailto", columnDefinition = "text")
    private String mailto;

    @Column(name = "attachment_path", length = 1024)
    private String attachmentPath;

    @Column(name = "sent_at")
    private OffsetDateTime sentAt;

    @Column(name = "updated_at")
    private OffsetDateTime updatedAt = OffsetDateTime.now();
}
