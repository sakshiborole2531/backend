package com.unichem.inventory.repo;

import com.unichem.inventory.domain.DirectoryConfiguration;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface DirectoryConfigurationRepository extends JpaRepository<DirectoryConfiguration, Long> {
    /** The application uses a single directory configuration row. */
    Optional<DirectoryConfiguration> findFirstByOrderByIdAsc();
}
