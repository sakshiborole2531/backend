package com.gxp.appstudio.domain;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import java.util.Set;
import java.util.TreeSet;

/** A role with its permissions. The scope limits which records its holders see: all, plant or dept. */
@Entity
@Table(name = "role")
public class Role {

    @Id
    @Column(name = "name", nullable = false)
    public String name;

    @Column(name = "description", nullable = false)
    public String description = "";

    @Column(name = "scope", nullable = false)
    public String scope = "all";

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "role_permission", joinColumns = @JoinColumn(name = "role_name"))
    @Column(name = "permission", nullable = false)
    public Set<String> permissions = new TreeSet<>();
}
