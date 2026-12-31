package com.gxp.appstudio.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;

/** A role an employee holds on a GxP asset, granted by an approved access request. */
@Entity
@Table(name = "asset_access")
public class AssetAccess {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    public Long id;

    @Column(name = "employee_id", nullable = false)
    public String employeeId;

    @Column(name = "asset_code", nullable = false)
    public String assetCode;

    @Column(name = "role_name", nullable = false)
    public String roleName;

    @Column(name = "from_date")
    public LocalDate fromDate;

    @Column(name = "till_date")
    public LocalDate tillDate;

    @Column(name = "request_id", nullable = false)
    public String requestId = "";

    @Column(name = "account_id", nullable = false)
    public String accountId = "";

    @Column(name = "status", nullable = false)
    public String status;

    @Column(name = "created_at", nullable = false)
    public Instant createdAt;
}
