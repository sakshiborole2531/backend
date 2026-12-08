package com.unichem.inventory.repo;

import com.unichem.inventory.domain.EmailConfiguration;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface EmailConfigurationRepository extends JpaRepository<EmailConfiguration, Long> {
    List<EmailConfiguration> findAllByOrderByUpdatedAtDescIdDesc();
    List<EmailConfiguration> findByActionKeyIgnoreCaseOrderByUpdatedAtDescIdDesc(String actionKey);
}
