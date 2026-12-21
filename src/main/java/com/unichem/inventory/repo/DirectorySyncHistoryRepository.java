package com.unichem.inventory.repo;

import com.unichem.inventory.domain.DirectorySyncHistory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface DirectorySyncHistoryRepository extends JpaRepository<DirectorySyncHistory, Long> {
    List<DirectorySyncHistory> findTop100ByOrderByStartedAtDescIdDesc();

    List<DirectorySyncHistory> findAllByOrderByStartedAtDescIdDesc();

    boolean existsByFileHashAndStatus(String fileHash, String status);

    Optional<DirectorySyncHistory> findFirstByFileHashAndStatusOrderByStartedAtDescIdDesc(String fileHash, String status);
}
