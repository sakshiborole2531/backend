package com.gxp.appstudio.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/** An application that users run. Its design lives in the versions. */
@Entity
@Table(name = "application")
public class Application {

    @Id
    @Column(name = "id", nullable = false)
    public String id;

    @Column(name = "code", nullable = false)
    public String code;

    @Column(name = "name", nullable = false)
    public String name;

    @Column(name = "description", nullable = false)
    public String description = "";

    @Column(name = "category")
    public Integer category;

    @Column(name = "status", nullable = false)
    public String status;

    @Column(name = "owner_id", nullable = false)
    public String ownerId = "";

    @Column(name = "grant_only", nullable = false)
    public boolean grantOnly;

    @Column(name = "live_version", nullable = false)
    public String liveVersion;

    @Version
    @Column(name = "version", nullable = false)
    public Integer version;
}
