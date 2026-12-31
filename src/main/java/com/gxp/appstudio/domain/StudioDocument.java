package com.gxp.appstudio.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;

/** One part of the design workspace of a person, exactly as the designer saved it. */
@Entity
@Table(name = "studio_document")
@IdClass(StudioDocument.Key.class)
public class StudioDocument {

    @Id
    @Column(name = "user_id", nullable = false)
    public String userId;

    @Id
    @Column(name = "doc_key", nullable = false)
    public String docKey;

    @Column(name = "content", nullable = false)
    public String content;

    @Column(name = "updated_at", nullable = false)
    public Instant updatedAt;

    public record Key(String userId, String docKey) implements Serializable {
    }
}
