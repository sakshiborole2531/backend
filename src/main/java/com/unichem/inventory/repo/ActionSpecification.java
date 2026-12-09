package com.unichem.inventory.repo;

import com.unichem.inventory.domain.ActionItem;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class ActionSpecification {

    public static Specification<ActionItem> filter(
            Set<String> allowedPlants,
            Set<String> inactivePlants,
            String bu,
            String plant,
            String department,
            String category,
            String stockStatus,
            String priority,
            String owner,
            String status,
            String stage,
            String function,
            String due,
            Long personId,
            String escalationStatus,
            Boolean overdue,
            String q,
            String materialCode,
            String batch,
            String material
    ) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            // 1. Plant scope & active plants
            if (inactivePlants != null && !inactivePlants.isEmpty()) {
                predicates.add(cb.or(
                        cb.isNull(root.get("plant")),
                        cb.not(root.get("plant").in(inactivePlants))
                ));
            }
            if (allowedPlants != null) {
                predicates.add(cb.or(
                        cb.isNull(root.get("plant")),
                        root.get("plant").in(allowedPlants)
                ));
            }

            // 2. Business Unit
            if (bu != null && !bu.isBlank() && !"All".equalsIgnoreCase(bu)) {
                predicates.add(cb.equal(cb.upper(root.get("buCode")), bu.trim().toUpperCase()));
            }

            // 3. Plant
            if (plant != null && !plant.isBlank() && !"All".equalsIgnoreCase(plant)) {
                predicates.add(cb.equal(cb.upper(root.get("plant")), plant.trim().toUpperCase()));
            }

            // 4. Department
            if (department != null && !department.isBlank() && !"All".equalsIgnoreCase(department)) {
                predicates.add(cb.equal(cb.upper(root.get("department")), department.trim().toUpperCase()));
            }

            // 5. Category (matType)
            if (category != null && !category.isBlank() && !"All".equalsIgnoreCase(category)) {
                predicates.add(cb.equal(cb.upper(root.get("matType")), category.trim().toUpperCase()));
            }

            // 6. Stock Status
            if (stockStatus != null && !stockStatus.isBlank() && !"All".equalsIgnoreCase(stockStatus)) {
                predicates.add(cb.like(cb.upper(root.get("stockStatus")), "%" + stockStatus.trim().toUpperCase() + "%"));
            }

            // 7. Priority (P1, P2, P3)
            if (priority != null && !priority.isBlank() && !"All".equalsIgnoreCase(priority)) {
                predicates.add(cb.equal(cb.upper(root.get("priority")), priority.trim().toUpperCase()));
            }

            // 8. Function
            if (function != null && !function.isBlank() && !"All".equalsIgnoreCase(function)) {
                predicates.add(cb.equal(cb.upper(root.get("functionName")), function.trim().toUpperCase()));
            }

            // 9. Person ID
            if (personId != null) {
                predicates.add(cb.equal(root.get("personId"), personId));
            }

            // 10. Owner (person or ownerId)
            if (owner != null && !owner.isBlank() && !"All".equalsIgnoreCase(owner)) {
                String ownerPattern = "%" + owner.trim().toLowerCase() + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("person")), ownerPattern),
                        cb.like(cb.lower(root.get("ownerId")), ownerPattern)
                ));
            }

            // 11. Stage filter (PRIORITIZED, OWNED, IN_ACTION, CLOSED, OPEN)
            if (stage != null && !stage.isBlank() && !"All".equalsIgnoreCase(stage)) {
                String st = stage.trim().toUpperCase();
                if ("OPEN".equals(st)) {
                    predicates.add(cb.and(
                            cb.notEqual(cb.upper(root.get("status")), "CLOSED"),
                            cb.notEqual(cb.upper(root.get("stage")), "CLOSED")
                    ));
                } else if ("PRIORITIZED".equals(st)) {
                    predicates.add(cb.or(
                            cb.equal(cb.upper(root.get("stage")), "PRIORITIZED"),
                            cb.equal(cb.upper(root.get("stage")), "AWAITING_OWNER"),
                            cb.equal(cb.upper(root.get("status")), "AWAITING_OWNER")
                    ));
                } else if ("OWNED".equals(st)) {
                    predicates.add(cb.equal(cb.upper(root.get("stage")), "OWNED"));
                } else if ("IN_ACTION".equals(st) || "IN ACTION".equals(st)) {
                    predicates.add(cb.or(
                            cb.equal(cb.upper(root.get("stage")), "IN_ACTION"),
                            cb.equal(cb.upper(root.get("stage")), "IN ACTION")
                    ));
                } else if ("CLOSED".equals(st)) {
                    predicates.add(cb.or(
                            cb.equal(cb.upper(root.get("stage")), "CLOSED"),
                            cb.equal(cb.upper(root.get("status")), "CLOSED")
                    ));
                } else {
                    predicates.add(cb.equal(cb.upper(root.get("stage")), st));
                }
            }

            // 12. Status filter (OPEN, CLOSED, AWAITING_OWNER)
            if (status != null && !status.isBlank() && !"All".equalsIgnoreCase(status)) {
                String s = status.trim().toUpperCase();
                if ("CLOSED".equals(s)) {
                    predicates.add(cb.or(
                            cb.equal(cb.upper(root.get("status")), "CLOSED"),
                            cb.equal(cb.upper(root.get("stage")), "CLOSED")
                    ));
                } else if ("OPEN".equals(s)) {
                    predicates.add(cb.and(
                            cb.notEqual(cb.upper(root.get("status")), "CLOSED"),
                            cb.notEqual(cb.upper(root.get("stage")), "CLOSED")
                    ));
                } else if ("AWAITING_OWNER".equals(s)) {
                    predicates.add(cb.or(
                            cb.equal(cb.upper(root.get("status")), "AWAITING_OWNER"),
                            cb.equal(cb.upper(root.get("stage")), "PRIORITIZED")
                    ));
                } else {
                    predicates.add(cb.or(
                            cb.equal(cb.upper(root.get("status")), s),
                            cb.equal(cb.upper(root.get("stage")), s)
                    ));
                }
            }

            // 13. Due filter (ALL, DUE_7_DAYS, OVERDUE, CLOSED_MTD)
            if (due != null && !due.isBlank() && !"All".equalsIgnoreCase(due)) {
                String d = due.trim().toUpperCase();
                LocalDate today = LocalDate.now();
                if ("DUE_7_DAYS".equals(d) || "DUE_7".equals(d) || "7D".equals(d) || "DUE7".equals(d) || "DUE7D".equals(d) || "DUE_7D".equals(d)) {
                    predicates.add(cb.and(
                            cb.notEqual(cb.upper(root.get("status")), "CLOSED"),
                            cb.notEqual(cb.upper(root.get("stage")), "CLOSED"),
                            cb.isNotNull(root.get("targetDate")),
                            cb.greaterThanOrEqualTo(root.get("targetDate"), today),
                            cb.lessThanOrEqualTo(root.get("targetDate"), today.plusDays(7))
                    ));
                } else if ("OVERDUE".equals(d)) {
                    predicates.add(cb.and(
                            cb.notEqual(cb.upper(root.get("status")), "CLOSED"),
                            cb.notEqual(cb.upper(root.get("stage")), "CLOSED"),
                            cb.isNotNull(root.get("targetDate")),
                            cb.lessThan(root.get("targetDate"), today)
                    ));
                } else if ("CLOSEDMTD".equals(d) || "CLOSED_MTD".equals(d)) {
                    LocalDate firstOfMonth = today.withDayOfMonth(1);
                    predicates.add(cb.and(
                            cb.or(
                                    cb.equal(cb.upper(root.get("status")), "CLOSED"),
                                    cb.equal(cb.upper(root.get("stage")), "CLOSED")
                            ),
                            cb.isNotNull(root.get("closedDate")),
                            cb.greaterThanOrEqualTo(root.get("closedDate"), firstOfMonth),
                            cb.lessThanOrEqualTo(root.get("closedDate"), today)
                    ));
                }
            }

            // 14. Overdue boolean flag
            if (Boolean.TRUE.equals(overdue)) {
                predicates.add(cb.and(
                        cb.notEqual(cb.upper(root.get("status")), "CLOSED"),
                        cb.notEqual(cb.upper(root.get("stage")), "CLOSED"),
                        cb.isNotNull(root.get("targetDate")),
                        cb.lessThan(root.get("targetDate"), LocalDate.now())
                ));
            }

            // 15. Escalation Status
            if (escalationStatus != null && !escalationStatus.isBlank() && !"All".equalsIgnoreCase(escalationStatus)) {
                if ("ESCALATED".equalsIgnoreCase(escalationStatus) || "TRUE".equalsIgnoreCase(escalationStatus)) {
                    predicates.add(cb.or(
                            cb.isTrue(root.get("escalation")),
                            cb.isNotNull(root.get("escalationStatus")),
                            cb.and(
                                    cb.notEqual(cb.upper(root.get("status")), "CLOSED"),
                                    cb.notEqual(cb.upper(root.get("stage")), "CLOSED"),
                                    cb.isNotNull(root.get("targetDate")),
                                    cb.lessThan(root.get("targetDate"), LocalDate.now())
                            )
                    ));
                } else {
                    predicates.add(cb.like(cb.upper(root.get("escalationStatus")), "%" + escalationStatus.trim().toUpperCase() + "%"));
                }
            }

            // 16. Material Code
            if (materialCode != null && !materialCode.isBlank()) {
                predicates.add(cb.like(cb.lower(root.get("code")), "%" + materialCode.trim().toLowerCase() + "%"));
            }

            // 17. Batch
            if (batch != null && !batch.isBlank()) {
                predicates.add(cb.like(cb.lower(root.get("batch")), "%" + batch.trim().toLowerCase() + "%"));
            }

            // 18. Material description
            if (material != null && !material.isBlank()) {
                predicates.add(cb.like(cb.lower(root.get("name")), "%" + material.trim().toLowerCase() + "%"));
            }

            // 19. General text search `q`
            if (q != null && !q.isBlank()) {
                String term = "%" + q.trim().toLowerCase() + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("code")), term),
                        cb.like(cb.lower(root.get("name")), term),
                        cb.like(cb.lower(root.get("batch")), term),
                        cb.like(cb.lower(root.get("plant")), term),
                        cb.like(cb.lower(root.get("person")), term),
                        cb.like(cb.lower(root.get("plan")), term),
                        cb.like(cb.lower(root.get("actionPlan")), term),
                        cb.like(cb.lower(root.get("remarks")), term),
                        cb.like(cb.lower(root.get("exception")), term)
                ));
            }

            return predicates.isEmpty() ? cb.conjunction() : cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    public static Specification<ActionItem> filter(
            Set<String> allowedPlants,
            Set<String> inactivePlants,
            String bu,
            String plant,
            String department,
            String category,
            String stockStatus,
            String priority,
            String owner,
            String status,
            String escalationStatus,
            Boolean overdue,
            String q,
            String materialCode,
            String batch,
            String material
    ) {
        return filter(allowedPlants, inactivePlants, bu, plant, department, category, stockStatus,
                priority, owner, status, null, null, null, null, escalationStatus, overdue,
                q, materialCode, batch, material);
    }
}
