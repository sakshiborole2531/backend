package com.gxp.appstudio.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AccessGrantRepository extends JpaRepository<AccessGrant, Long> {

    List<AccessGrant> findByUserIdAndStatus(String userId, String status);

    List<AccessGrant> findByApplicationIdOrderByGrantedAtDesc(String applicationId);

    List<AccessGrant> findByStatus(String status);
}
