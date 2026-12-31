package com.gxp.appstudio.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;

/** Access of one person to one application or form. It takes the place of the access by role. */
@Entity
@Table(name = "access_grant")
public class AccessGrant {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    public Long id;

    @Column(name = "user_id", nullable = false)
    public String userId;

    @Column(name = "application_id", nullable = false)
    public String applicationId;

    @Column(name = "form_id", nullable = false)
    public String formId = "";

    @Column(name = "capabilities", nullable = false)
    public String capabilities = "";

    @Column(name = "blocked", nullable = false)
    public boolean blocked;

    @Column(name = "expires_on")
    public LocalDate expiresOn;

    @Column(name = "reason", nullable = false)
    public String reason;

    @Column(name = "granted_by", nullable = false)
    public String grantedBy;

    @Column(name = "granted_at", nullable = false)
    public Instant grantedAt;

    @Column(name = "status", nullable = false)
    public String status;
}
