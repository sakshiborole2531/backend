package com.gxp.appstudio.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** An electronic signature. Rows are never changed. */
@Entity
@Table(name = "signature")
public class Signature {

    @Id
    @Column(name = "id", nullable = false)
    public String id;

    @Column(name = "user_id", nullable = false)
    public String userId;

    @Column(name = "user_name", nullable = false)
    public String userName;

    @Column(name = "reference", nullable = false)
    public String reference;

    @Column(name = "revision", nullable = false)
    public String revision;

    @Column(name = "meaning", nullable = false)
    public String meaning;

    @Column(name = "data_hash", nullable = false)
    public String dataHash;

    @Column(name = "comment", nullable = false)
    public String comment = "";

    @Column(name = "application_id", nullable = false)
    public String applicationId = "";

    @Column(name = "signed_at_ms", nullable = false)
    public long signedAtMs;

    @Column(name = "seal", nullable = false)
    public String seal;
}
