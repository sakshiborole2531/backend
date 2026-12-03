package com.unichem.inventory.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;

@Entity
@Table(name = "import_history")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class ImportHistory {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "configuration_id")
    private Long configurationId;

    @Column(name = "file_name", nullable = false, length = 255)
    private String fileName;

    @Column(name = "file_path", nullable = false, length = 760)
    private String filePath;

    @Column(name = "file_size", nullable = false)
    private long fileSize;

    @Column(name = "file_modified_at")
    private OffsetDateTime fileModifiedAt;

    @Column(name = "file_sha256", length = 64)
    private String fileSha256;

    /** SHA-256 of the previously imported/replaced file version, if any. */
    @Column(name = "previous_file_sha256", length = 64)
    private String previousFileSha256;

    /** SHA-256 of the new/current file version processed by this run (mirrors fileSha256 for sync log clarity). */
    @Column(name = "new_file_sha256", length = 64)
    private String newFileSha256;

    /** True when this run detected a new file version and replaced the physical file in the configured folder. */
    @Column(name = "file_replaced", nullable = false)
    private boolean fileReplaced = false;

    /** Physical-file event for this run: NO_CHANGE, NEW_FILE, REPLACED or NONE. */
    @Column(name = "file_event", length = 20)
    private String fileEvent;

    @Column(name = "import_type", nullable = false, length = 20)
    private String importType; // MANUAL | AUTOMATIC

    @Column(name = "import_started_at", nullable = false)
    private OffsetDateTime importStartedAt = OffsetDateTime.now();

    @Column(name = "import_completed_at")
    private OffsetDateTime importCompletedAt;

    @Column(name = "total_records", nullable = false)
    private int totalRecords;

    @Column(name = "successful_records", nullable = false)
    private int successfulRecords;

    @Column(name = "failed_records", nullable = false)
    private int failedRecords;

    @Column(name = "added_records", nullable = false)
    private int addedRecords;

    @Column(name = "updated_records", nullable = false)
    private int updatedRecords;

    @Column(name = "records_read", nullable = false)
    private int recordsRead;

    @Column(name = "records_inserted", nullable = false)
    private int recordsInserted;

    @Column(name = "records_updated", nullable = false)
    private int recordsUpdated;

    @Column(name = "records_skipped", nullable = false)
    private int recordsSkipped;

    @Column(nullable = false, length = 20)
    private String status = "PENDING"; // PENDING | RUNNING | SUCCESS | FAILED | SKIPPED | CANCELLED

    @Column(name = "error_message", length = 2000)
    private String errorMessage;

    @Column(name = "executed_by", length = 60)
    private String executedBy;

    @Column(name = "execution_duration", nullable = false)
    private long executionDuration;
}
