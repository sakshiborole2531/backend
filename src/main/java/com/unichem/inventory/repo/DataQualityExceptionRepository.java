package com.unichem.inventory.repo;

import com.unichem.inventory.domain.DataQualityException;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.List;
import java.util.Optional;

public interface DataQualityExceptionRepository
        extends JpaRepository<DataQualityException, Long>, JpaSpecificationExecutor<DataQualityException> {
    long countByStatus(String status);
    List<DataQualityException> findAllByStatus(String status);
    Optional<DataQualityException> findByDedupeKey(String dedupeKey);
    List<DataQualityException> findAllByInventoryId(Long inventoryId);
}
