package com.unichem.inventory.repo;

import com.unichem.inventory.domain.ExceptionApproval;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.List;

public interface ExceptionApprovalRepository
        extends JpaRepository<ExceptionApproval, Long>, JpaSpecificationExecutor<ExceptionApproval> {
    List<ExceptionApproval> findAllByOrderByApprovedAtDesc();
    boolean existsByIssueIdAndStatusIgnoreCase(Long issueId, String status);
}
