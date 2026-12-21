package com.unichem.inventory.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;

/** One row per AD CSV import attempt (including duplicate-file SKIPPED detections). */
@Entity
@Table(name = "directory_sync_history")
@Getter
@Setter
@NoArgsConstructor
public class DirectorySyncHistory {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "file_name", length = 255)
    private String fileName;

    @Column(name = "file_hash", nullable = false, length = 64)
    private String fileHash;

    @Column(name = "file_size")
    private Long fileSize;

    @Column(name = "sync_trigger", nullable = false, length = 40)
    private String trigger;

    @Column(name = "started_at", nullable = false)
    private OffsetDateTime startedAt = OffsetDateTime.now();

    @Column(name = "completed_at")
    private OffsetDateTime completedAt;

    @Column(name = "total_records", nullable = false)
    private Integer totalRecords = 0;

    @Column(name = "created_count", nullable = false)
    private Integer createdCount = 0;

    @Column(name = "updated_count", nullable = false)
    private Integer updatedCount = 0;

    @Column(name = "skipped_count", nullable = false)
    private Integer skippedCount = 0;

    @Column(name = "deactivated_count", nullable = false)
    private Integer deactivatedCount = 0;

    @Column(name = "failed_count", nullable = false)
    private Integer failedCount = 0;

    @Column(nullable = false, length = 20)
    private String status;

    @Column(columnDefinition = "text")
    private String message;

    @Column(name = "created_by", length = 120)
    private String createdBy;
}
