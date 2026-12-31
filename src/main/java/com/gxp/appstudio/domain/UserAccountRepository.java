package com.gxp.appstudio.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserAccountRepository extends JpaRepository<UserAccount, String> {

    List<UserAccount> findByStatusOrderByName(String status);

    List<UserAccount> findAllByOrderByName();
}
