package com.gxp.appstudio.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Map;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** A published design. Rows are never changed. */
@Entity
@Table(name = "application_version")
public class ApplicationVersion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    public Long id;

    @Column(name = "application_id", nullable = false)
    public String applicationId;

    @Column(name = "version_no", nullable = false)
    public String versionNo;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "config", nullable = false)
    public Map<String, Object> config;

    @Column(name = "config_hash", nullable = false)
    public String configHash;

    @Column(name = "notes", nullable = false)
    public String notes = "";

    @Column(name = "published_by", nullable = false)
    public String publishedBy;

    @Column(name = "published_at", nullable = false)
    public Instant publishedAt;
}
