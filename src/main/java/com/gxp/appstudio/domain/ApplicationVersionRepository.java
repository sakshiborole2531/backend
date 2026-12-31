package com.gxp.appstudio.domain;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ApplicationVersionRepository extends JpaRepository<ApplicationVersion, Long> {

    Optional<ApplicationVersion> findByApplicationIdAndVersionNo(String applicationId, String versionNo);

    List<ApplicationVersion> findByApplicationIdOrderByPublishedAtDesc(String applicationId);
}
