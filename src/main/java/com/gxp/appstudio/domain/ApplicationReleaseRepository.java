package com.gxp.appstudio.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ApplicationReleaseRepository extends JpaRepository<ApplicationRelease, Long> {

    List<ApplicationRelease> findAllByOrderByRequestedAtDesc();

    List<ApplicationRelease> findByStatus(String status);
}
