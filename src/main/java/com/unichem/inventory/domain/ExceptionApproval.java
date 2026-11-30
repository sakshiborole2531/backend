package com.unichem.inventory.domain;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/** Approval recorded against a data-quality exception on an inventory record. */
@Entity
@Table(name = "exception_approval")
@Getter @Setter @NoArgsConstructor
public class ExceptionApproval {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    /** Legacy V16 column; kept for backward compatibility and set to the exception id. */
    @Column(name = "issue_id", nullable = false) private Long issueId;
    @Column(name = "exception_id") private Long exceptionId;
    @Column(length = 40) private String code;
    @Column(length = 40) private String batch;
    @Column(length = 120) private String plant;
    @Column(name = "exception_text", length = 500) private String exception;
    @Column(name = "exception_type", length = 60) private String exceptionType;
    @Column(length = 200) private String source;
    @Column(name = "source_file", length = 255) private String sourceFile;
    @Column(length = 500) private String reason;
    @Column(length = 120) private String requester;
    @Column(length = 120) private String approver;
    @Column(name = "approved_by", length = 120) private String approvedBy;
    @Column(length = 30, nullable = false) private String status = "Approved";
    @Column(name = "previous_status", length = 20) private String previousStatus;
    @Column(name = "new_status", length = 20) private String newStatus;
    @Column(name = "created_at") private OffsetDateTime createdAt = OffsetDateTime.now();
    @Column(name = "created_date") private LocalDate createdDate;
    @Column(name = "approved_at") private OffsetDateTime approvedAt;
    @Column(name = "updated_at") private OffsetDateTime updatedAt;
}
