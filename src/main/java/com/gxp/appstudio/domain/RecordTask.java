package com.gxp.appstudio.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** A step that waits for a person, or was decided by one. */
@Entity
@Table(name = "record_task")
public class RecordTask {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    public Long id;

    @Column(name = "record_id", nullable = false)
    public String recordId;

    @Column(name = "revision", nullable = false)
    public int revision;

    @Column(name = "step_id", nullable = false)
    public String stepId = "";

    @Column(name = "name", nullable = false)
    public String name;

    @Column(name = "actor_type", nullable = false)
    public String actorType;

    @Column(name = "actor_value", nullable = false)
    public String actorValue = "";

    @Column(name = "assigned_to")
    public String assignedTo;

    @Column(name = "meaning", nullable = false)
    public String meaning;

    @Column(name = "signature_required", nullable = false)
    public boolean signatureRequired;

    @Column(name = "justification_required", nullable = false)
    public boolean justificationRequired;

    @Column(name = "escalate_to", nullable = false)
    public String escalateTo = "";

    @Column(name = "created_at", nullable = false)
    public Instant createdAt;

    @Column(name = "due_at", nullable = false)
    public Instant dueAt;

    @Column(name = "reminded_at")
    public Instant remindedAt;

    @Column(name = "escalated_at")
    public Instant escalatedAt;

    @Column(name = "status", nullable = false)
    public String status;

    @Column(name = "decided_by")
    public String decidedBy;

    @Column(name = "on_behalf_of")
    public String onBehalfOf;

    @Column(name = "decided_at")
    public Instant decidedAt;

    @Column(name = "comment", nullable = false)
    public String comment = "";
}
