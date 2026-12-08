package com.unichem.inventory.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;

/** A reusable email rule triggered by a backend business action. */
@Entity
@Table(name = "email_configuration")
@Getter
@Setter
@NoArgsConstructor
public class EmailConfiguration {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "action_key", nullable = false, length = 160)
    private String actionKey;

    @Column(name = "action_label", length = 200)
    private String actionLabel;

    @Column(name = "email_type", nullable = false, length = 40)
    private String emailType = "NOTIFICATION_ONLY";

    @Column(name = "recipients_to", columnDefinition = "text")
    private String recipientsTo;

    @Column(name = "recipients_cc", columnDefinition = "text")
    private String recipientsCc;

    @Column(name = "recipients_bcc", columnDefinition = "text")
    private String recipientsBcc;

    @Column(nullable = false, length = 300)
    private String subject;

    @Column(columnDefinition = "text")
    private String body;

    @Column(name = "report_name", length = 160)
    private String reportName;

    @Column(name = "report_format", length = 20)
    private String reportFormat;

    @Column(nullable = false)
    private Boolean active = true;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt = OffsetDateTime.now();

    @Column(name = "updated_by", length = 120)
    private String updatedBy;
}
