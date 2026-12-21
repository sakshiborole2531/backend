package com.unichem.inventory.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;

/** Singleton directory (LDAP/AD) integration configuration. Bind password is stored encrypted only. */
@Entity
@Table(name = "directory_configuration")
@Getter
@Setter
@NoArgsConstructor
public class DirectoryConfiguration {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "directory_type", nullable = false, length = 40)
    private String directoryType;

    @Column(name = "domain_or_tenant", length = 255)
    private String domainOrTenant;

    @Column(name = "ldap_server_endpoint", length = 255)
    private String ldapServerEndpoint;

    @Column(name = "base_dn", length = 500)
    private String baseDn;

    @Column(name = "group_filter", length = 255)
    private String groupFilter;

    @Column(name = "default_role", length = 80)
    private String defaultRole;

    @Column(name = "authentication_type", length = 40)
    private String authenticationType;

    @Column(name = "bind_username", length = 255)
    private String bindUsername;

    @Column(name = "encrypted_bind_password", columnDefinition = "text")
    private String encryptedBindPassword;

    @Column(name = "allow_registered_users_only", nullable = false)
    private Boolean allowRegisteredUsersOnly = false;

    @Column(nullable = false)
    private Boolean enabled = false;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt = OffsetDateTime.now();

    @Column(name = "created_by", length = 120)
    private String createdBy;

    @Column(name = "updated_by", length = 120)
    private String updatedBy;
}
