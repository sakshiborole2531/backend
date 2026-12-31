package com.gxp.appstudio.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** A record of an application. The field values follow the design of its version. */
@Entity
@Table(name = "app_record")
public class AppRecord {

    @Id
    @Column(name = "id", nullable = false)
    public String id;

    @Column(name = "application_id", nullable = false, updatable = false)
    public String applicationId;

    @Column(name = "form_id", nullable = false, updatable = false)
    public String formId = "";

    @Column(name = "version_no", nullable = false)
    public String versionNo;

    @Column(name = "revision", nullable = false)
    public int revision = 1;

    @Column(name = "status", nullable = false)
    public String status;

    @Column(name = "subject", nullable = false)
    public String subject = "";

    @Column(name = "plant", nullable = false)
    public String plant = "";

    @Column(name = "department", nullable = false)
    public String department = "";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "data", nullable = false)
    public Map<String, Object> data;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "queue", nullable = false)
    public List<Map<String, Object>> queue;

    @Column(name = "locked", nullable = false)
    public boolean locked;

    @Column(name = "created_by", nullable = false, updatable = false)
    public String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    public Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    public Instant updatedAt;

    @Column(name = "submitted_at")
    public Instant submittedAt;

    @Column(name = "completed_at")
    public Instant completedAt;

    @Version
    @Column(name = "version", nullable = false)
    public Integer version;
}
