package com.gxp.appstudio.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** An instrument or a GxP asset. */
@Entity
@Table(name = "inventory_item")
public class InventoryItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    public Long id;

    @Column(name = "kind", nullable = false)
    public String kind;

    @Column(name = "code", nullable = false)
    public String code;

    @Column(name = "name", nullable = false)
    public String name;

    @Column(name = "category", nullable = false)
    public String category = "";

    @Column(name = "plant", nullable = false)
    public String plant = "";

    @Column(name = "location", nullable = false)
    public String location = "";

    @Column(name = "serial_no", nullable = false)
    public String serialNo = "";

    @Column(name = "status", nullable = false)
    public String status;

    @Column(name = "gxp_critical", nullable = false)
    public boolean gxpCritical;

    @Column(name = "responsible", nullable = false)
    public String responsible = "";

    @Column(name = "next_due")
    public LocalDate nextDue;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "attributes", nullable = false)
    public Map<String, Object> attributes;

    @Column(name = "updated_by", nullable = false)
    public String updatedBy;

    @Column(name = "updated_at", nullable = false)
    public Instant updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    public Integer version;
}
