package com.unichem.inventory.domain;

import jakarta.persistence.*;
import lombok.*;
import java.time.OffsetDateTime;

/** A persisted data-quality exception raised against one inventory record. */
@Entity
@Table(name = "data_quality_exception")
@Getter @Setter @NoArgsConstructor
public class DataQualityException {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Column(name = "inventory_id", nullable = false) private Long inventoryId;
    @Column(name = "dedupe_key", nullable = false, unique = true, length = 400) private String dedupeKey;
    @Column(name = "bu_code", length = 40) private String buCode;
    @Column(nullable = false, length = 80) private String plant;
    @Column(nullable = false, length = 40) private String code;
    @Column(nullable = false, length = 40) private String batch = "";
    @Column(length = 200) private String source;
    @Column(name = "source_file", length = 255) private String sourceFile;
    @Column(name = "import_id") private Long importId;
    @Column(name = "exception_type", nullable = false, length = 60) private String exceptionType;
    @Column(name = "exception_message", nullable = false, length = 500) private String exceptionMessage;
    @Column(nullable = false, length = 20) private String status = "OPEN";
    @Column(name = "created_at", nullable = false) private OffsetDateTime createdAt = OffsetDateTime.now();
    @Column(name = "updated_at", nullable = false) private OffsetDateTime updatedAt = OffsetDateTime.now();
    @Column(name = "approved_at") private OffsetDateTime approvedAt;
    @Column(name = "approved_by", length = 120) private String approvedBy;
    @Column(name = "approval_reason", length = 500) private String approvalReason;
    @Column(name = "previous_status", length = 20) private String previousStatus;
    @Version private long version;

    @PreUpdate void touch() { updatedAt = OffsetDateTime.now(); }
}
