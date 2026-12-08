package com.unichem.inventory.repo;

import com.unichem.inventory.domain.EmailOutbox;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface EmailOutboxRepository extends JpaRepository<EmailOutbox, Long> {
    List<EmailOutbox> findAllByOrderByAtDesc();
}
