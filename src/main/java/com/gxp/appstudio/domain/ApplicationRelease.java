package com.gxp.appstudio.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Map;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** A design that waits for its release, or was decided. */
@Entity
@Table(name = "application_release")
public class ApplicationRelease {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    public Long id;

    @Column(name = "code", nullable = false)
    public String code;

    @Column(name = "name", nullable = false)
    public String name;

    @Column(name = "description", nullable = false)
    public String description = "";

    @Column(name = "category")
    public Integer category;

    @Column(name = "grant_only", nullable = false)
    public boolean grantOnly;

    @Column(name = "version_no", nullable = false)
    public String versionNo;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "config", nullable = false)
    public Map<String, Object> config;

    @Column(name = "config_hash", nullable = false)
    public String configHash;

    @Column(name = "notes", nullable = false)
    public String notes;

    @Column(name = "requested_by", nullable = false)
    public String requestedBy;

    @Column(name = "requested_at", nullable = false)
    public Instant requestedAt;

    @Column(name = "status", nullable = false)
    public String status;

    @Column(name = "decided_by")
    public String decidedBy;

    @Column(name = "decided_at")
    public Instant decidedAt;

    @Column(name = "comment", nullable = false)
    public String comment = "";

    @Version
    @Column(name = "version", nullable = false)
    public Integer version;
}
