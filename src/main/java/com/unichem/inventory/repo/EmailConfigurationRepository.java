package com.unichem.inventory.repo;

import com.unichem.inventory.domain.EmailConfiguration;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface EmailConfigurationRepository extends JpaRepository<EmailConfiguration, Long> {
    List<EmailConfiguration> findAllByOrderByUpdatedAtDescIdDesc();

    List<EmailConfiguration> findByActionKeyIgnoreCaseOrderByUpdatedAtDescIdDesc(String actionKey);

    /**
     * Deterministic latest-active rule for a trigger (e.g. action.assigned).
     * Derived {@code findFirst} query: Spring Data applies LIMIT 1, so when several
     * active configurations share the same actionKey only the most recently updated
     * one (id desc as tie-breaker) is returned and exactly one email is sent.
     * (A plain @Query returning Optional would use single-result execution and fail
     * with a non-unique result when multiple active rules exist.)
     */
    Optional<EmailConfiguration> findFirstByActionKeyIgnoreCaseAndActiveTrueOrderByUpdatedAtDescIdDesc(String actionKey);
}
