package com.gxp.appstudio.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** One line in the history of a record. */
@Entity
@Table(name = "record_history")
public class RecordHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    public Long id;

    @Column(name = "record_id", nullable = false)
    public String recordId;

    @Column(name = "at", nullable = false)
    public Instant at;

    @Column(name = "user_id", nullable = false)
    public String userId;

    @Column(name = "action", nullable = false)
    public String action;

    @Column(name = "comment", nullable = false)
    public String comment = "";
}
