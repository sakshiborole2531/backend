package com.unichem.inventory.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;

@Entity
@Table(name = "automatic_import_configuration")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class AutomaticImportConfiguration {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "organization_id", nullable = false, unique = true)
    private Long organizationId = 1L;

    @Column(nullable = false)
    private boolean enabled = false;

    @Column(name = "configured_folder_path", nullable = false, length = 500)
    private String configuredFolderPath = "C:\\Inventory_Sap";

    @Column(name = "configured_file_name", nullable = false, length = 255)
    private String configuredFileName = "Material_Inventory.xlsx";

    @Column(name = "configured_file_path", nullable = false, length = 760)
    private String configuredFilePath = "C:\\Inventory_Sap\\Material_Inventory.xlsx";

    @Column(name = "import_frequency_hours", nullable = false)
    private int importFrequencyHours = 24;

    @Column(name = "import_mode", nullable = false, length = 40)
    private String importMode = "UPSERT";

    /** IANA timezone used for every dynamic daily schedule (default Asia/Kolkata). */
    @Column(nullable = false, length = 64)
    private String timezone = "Asia/Kolkata";

    @Column(name = "scheduled_start_time", nullable = false, length = 5)
    private String scheduledStartTime = "06:00";

    @Column(name = "skip_unchanged_file", nullable = false)
    private boolean skipUnchangedFile = true;

    @Column(name = "scope_bu_code", length = 40)
    private String scopeBuCode;

    @Column(name = "scope_plant_name", length = 80)
    private String scopePlantName;

    @Column(name = "first_execution_at")
    private OffsetDateTime firstExecutionAt;

    @Column(name = "last_execution_at")
    private OffsetDateTime lastExecutionAt;

    @Column(name = "last_successful_import_at")
    private OffsetDateTime lastSuccessfulImportAt;

    @Column(name = "last_imported_file_modified_at")
    private OffsetDateTime lastImportedFileModifiedAt;

    @Column(name = "last_imported_file_size")
    private Long lastImportedFileSize;

    @Column(name = "last_imported_file_sha256", length = 64)
    private String lastImportedFileSha256;

    /**
     * Lifecycle of the physical file currently sitting in the SAP Integration folder.
     * This is deliberately separate from import_history: a new physical file can have
     * the same SHA-256 as a previously imported file and must still be a NEW_FILE event.
     */
    @Column(name = "current_file_present", nullable = false)
    private boolean currentFilePresent = false;

    @Column(name = "current_file_path", length = 760)
    private String currentFilePath;

    @Column(name = "current_file_sha256", length = 64)
    private String currentFileSha256;

    @Column(name = "current_file_size")
    private Long currentFileSize;

    @Column(name = "current_file_modified_at")
    private OffsetDateTime currentFileModifiedAt;

    @Column(name = "current_file_created_at")
    private OffsetDateTime currentFileCreatedAt;

    @Column(name = "current_file_processed_at")
    private OffsetDateTime currentFileProcessedAt;

    @Column(name = "current_file_history_id")
    private Long currentFileHistoryId;

    @Column(name = "next_execution_at")
    private OffsetDateTime nextExecutionAt;

    @Column(name = "last_import_status", nullable = false, length = 40)
    private String lastImportStatus = "DISABLED";

    @Column(name = "last_import_message", length = 2000)
    private String lastImportMessage;

    @Column(name = "lock_acquired_at")
    private OffsetDateTime lockAcquiredAt;

    @Column(name = "locked_by", length = 120)
    private String lockedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt = OffsetDateTime.now();

    @Column(name = "created_by", length = 60)
    private String createdBy;

    @Column(name = "updated_by", length = 60)
    private String updatedBy;

    @Version
    private long version;

    @PrePersist
    void onCreate() {
        OffsetDateTime now = OffsetDateTime.now();
        if (this.createdAt == null) this.createdAt = now;
        this.updatedAt = now;
        if (this.organizationId == null) this.organizationId = 1L;
        if (this.importFrequencyHours <= 0) this.importFrequencyHours = 24;
        if (this.importMode == null || this.importMode.isBlank()) this.importMode = "UPSERT";
        if (this.timezone == null || this.timezone.isBlank()) this.timezone = "Asia/Kolkata";
        if (this.scheduledStartTime == null || this.scheduledStartTime.isBlank()) this.scheduledStartTime = "06:00";
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = OffsetDateTime.now();
    }
}
