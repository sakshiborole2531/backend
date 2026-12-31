package com.gxp.appstudio.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;

/** One person acts for another during a period. */
@Entity
@Table(name = "delegation")
public class Delegation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    public Long id;

    @Column(name = "from_user", nullable = false)
    public String fromUser;

    @Column(name = "to_user", nullable = false)
    public String toUser;

    @Column(name = "application_id", nullable = false)
    public String applicationId = "";

    @Column(name = "starts_on", nullable = false)
    public LocalDate startsOn;

    @Column(name = "ends_on", nullable = false)
    public LocalDate endsOn;

    @Column(name = "reason", nullable = false)
    public String reason;

    @Column(name = "ended", nullable = false)
    public boolean ended;
}
