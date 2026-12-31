package com.gxp.appstudio.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** A message in the bell of one person. */
@Entity
@Table(name = "notification")
public class Notification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    public Long id;

    @Column(name = "user_id", nullable = false)
    public String userId;

    @Column(name = "at", nullable = false)
    public Instant at;

    @Column(name = "kind", nullable = false)
    public String kind;

    @Column(name = "message", nullable = false)
    public String message;

    @Column(name = "record_id", nullable = false)
    public String recordId = "";

    @Column(name = "read", nullable = false)
    public boolean read;
}
