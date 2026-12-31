package com.gxp.appstudio.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** One audit trail event. It holds the hash of the event before it. Rows are never changed. */
@Entity
@Table(name = "audit_entry")
public class AuditEntry {

    @Id
    @Column(name = "seq", nullable = false)
    public Long seq;

    @Column(name = "at_ms", nullable = false)
    public long atMs;

    @Column(name = "user_id", nullable = false)
    public String userId;

    @Column(name = "action", nullable = false)
    public String action;

    @Column(name = "application_id", nullable = false)
    public String applicationId = "";

    @Column(name = "reference", nullable = false)
    public String reference = "";

    @Column(name = "field", nullable = false)
    public String field = "";

    @Column(name = "old_value", nullable = false)
    public String oldValue = "";

    @Column(name = "new_value", nullable = false)
    public String newValue = "";

    @Column(name = "reason", nullable = false)
    public String reason = "";

    @Column(name = "prev_hash", nullable = false)
    public String prevHash;

    @Column(name = "hash", nullable = false)
    public String hash;
}
