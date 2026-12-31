package com.gxp.appstudio.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DelegationRepository extends JpaRepository<Delegation, Long> {

    List<Delegation> findByToUserAndEnded(String toUser, boolean ended);

    List<Delegation> findByFromUserOrderByStartsOnDesc(String fromUser);

    List<Delegation> findByToUserOrderByStartsOnDesc(String toUser);
}
