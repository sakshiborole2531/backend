package com.unichem.inventory.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalTime;
import java.time.OffsetDateTime;

/** One user-managed daily execution time belonging to an automatic import configuration. */
@Entity
@Table(
        name = "sap_import_schedule",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_sap_import_schedule_config_time",
                columnNames = {"scheduler_config_id", "schedule_time"}))
@Getter
@Setter
@NoArgsConstructor
public class SapImportSchedule {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "scheduler_config_id", nullable = false)
    private Long schedulerConfigId;

    /** Stored as a proper SQL TIME; exposed to the UI as HH:mm. */
    @Column(name = "schedule_time", nullable = false)
    private LocalTime scheduleTime;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt = OffsetDateTime.now();

    @PrePersist
    void onCreate() {
        OffsetDateTime now = OffsetDateTime.now();
        if (createdAt == null) createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = OffsetDateTime.now();
    }
}
