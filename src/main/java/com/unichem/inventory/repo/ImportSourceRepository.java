package com.unichem.inventory.repo;

import com.unichem.inventory.domain.ImportSource;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ImportSourceRepository extends JpaRepository<ImportSource, Long> {
    Optional<ImportSource> findTopByOrderByImportedAtDescIdDesc();
}
