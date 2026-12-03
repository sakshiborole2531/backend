package com.unichem.inventory.repo;

import com.unichem.inventory.domain.AutomaticImportConfiguration;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

public interface AutomaticImportConfigurationRepository extends JpaRepository<AutomaticImportConfiguration, Long> {
    Optional<AutomaticImportConfiguration> findByOrganizationId(Long organizationId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM AutomaticImportConfiguration c WHERE c.organizationId = :orgId")
    Optional<AutomaticImportConfiguration> findByOrganizationIdForUpdate(@Param("orgId") Long organizationId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM AutomaticImportConfiguration c WHERE c.id = :id")
    Optional<AutomaticImportConfiguration> findByIdForUpdate(@Param("id") Long id);

    /**
     * Atomically claims the import lock in one database statement. This works even when the
     * service calls it from within the same bean, and across multiple application instances.
     * Returns 1 only if the row was unlocked or its previous lock had expired.
     */
    @Modifying
    @Transactional
    @Query("""
            UPDATE AutomaticImportConfiguration c
               SET c.lockAcquiredAt = :now,
                   c.lockedBy = :actor,
                   c.lastExecutionAt = :now,
                   c.lastImportStatus = 'RUNNING',
                   c.updatedAt = :now
             WHERE c.id = :id
               AND (c.lockAcquiredAt IS NULL OR c.lockAcquiredAt < :staleBefore)
            """)
    int claimLock(
            @Param("id") Long id,
            @Param("actor") String actor,
            @Param("now") OffsetDateTime now,
            @Param("staleBefore") OffsetDateTime staleBefore);

    List<AutomaticImportConfiguration> findByEnabledTrue();
}
