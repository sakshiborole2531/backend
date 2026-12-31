package com.gxp.appstudio.domain;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ApplicationRepository extends JpaRepository<Application, String> {

    List<Application> findAllByOrderByName();

    Optional<Application> findByCode(String code);

    Optional<Application> findByName(String name);
}
