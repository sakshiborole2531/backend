package com.unichem.inventory.domain;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;

@Entity @Table(name = "action_item")
@Getter @Setter @NoArgsConstructor
public class ActionItem {
    @Id private String id;
    @Column(name = "inventory_id") private Long inventoryId;
    @Column(name = "item_key") private String itemKey;
    @Column(name = "bu_code") private String buCode;
    private String plant;
    private String code;
    private String name;
    private String batch;
    @Column(name = "mat_type") private String matType;
    private String department;
    @Column(name = "stock_status") private String stockStatus;
    @Column(name = "value_at_raise") private BigDecimal valueAtRaise;
    private String exception;
    @Column(name = "action_type", nullable = false) private String actionType;
    @Column(nullable = false) private String plan;
    @Column(name = "action_plan") private String actionPlan;
    @Column(nullable = false) private String priority = "P3";
    @Column(name = "risk_score") private Integer riskScore = 0;
    @Column(name = "function_name", nullable = false) private String functionName;
    private String person;
    @Column(name = "person_id") private Long personId;
    @Column(name = "owner_id") private String ownerId;
    @Column(name = "created_date") private LocalDate createdDate = LocalDate.now();
    @Column(name = "target_date") private LocalDate targetDate;
    @Column(nullable = false) private String stage = "Prioritized";
    @Column(nullable = false) private String status = "OPEN";
    private String remarks;
    @Column private Boolean escalation = false;
    @Column(name = "escalation_level") private String escalationLevel;
    @Column(name = "escalation_status") private String escalationStatus;
    @Column(name = "escalated_by") private String escalatedBy;
    @Column(name = "escalated_at") private OffsetDateTime escalatedAt;
    @Column(name = "escalation_remarks") private String escalationRemarks;
    @Column(name = "assigned_at") private OffsetDateTime assignedAt;
    @Column(name = "assigned_by") private String assignedBy;
    @Column(name = "closed_date") private LocalDate closedDate;
    @Column(name = "closed_at") private OffsetDateTime closedAt;
    private String closure;
    @Column(name = "closure_remarks") private String closureRemarks;
    @Column(name = "closed_by") private String closedBy;
    @Column(name = "created_by") private String createdBy;
    @Column(name = "updated_by") private String updatedBy;
    @Column(name = "age_days") private Integer ageDays;
    @Column(name = "shelf_life_days") private Integer shelfLifeDays;
    @Column(name = "created_at") private OffsetDateTime createdAt = OffsetDateTime.now();
    @Column(name = "updated_at") private OffsetDateTime updatedAt = OffsetDateTime.now();
    @Version private long version;

    public String getActionPlan() {
        return actionPlan != null && !actionPlan.isBlank() ? actionPlan : plan;
    }

    public void setActionPlan(String ap) {
        this.actionPlan = ap;
        if (this.plan == null || this.plan.isBlank()) this.plan = ap;
    }

    public void setPlan(String p) {
        this.plan = p;
        if (this.actionPlan == null || this.actionPlan.isBlank()) this.actionPlan = p;
    }

    public String getClosureRemarks() {
        return closureRemarks != null && !closureRemarks.isBlank() ? closureRemarks : closure;
    }

    public void setClosureRemarks(String cr) {
        this.closureRemarks = cr;
        if (this.closure == null || this.closure.isBlank()) this.closure = cr;
    }

    public void setClosure(String c) {
        this.closure = c;
        if (this.closureRemarks == null || this.closureRemarks.isBlank()) this.closureRemarks = c;
    }

    public String getFunction() {
        return this.functionName;
    }

    public void setFunction(String f) {
        this.functionName = f;
    }

    public boolean isEscalated() {
        return Boolean.TRUE.equals(escalation) || (escalationStatus != null && !escalationStatus.isBlank());
    }

    @PreUpdate void touch() { updatedAt = OffsetDateTime.now(); }
}
