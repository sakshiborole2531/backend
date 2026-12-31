package com.gxp.appstudio.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

    List<Notification> findTop100ByUserIdOrderByAtDescIdDesc(String userId);

    long countByUserIdAndRead(String userId, boolean read);

    @Modifying
    @Query(value = "update notification set read = true where user_id = :user and not read", nativeQuery = true)
    int markAllRead(@Param("user") String user);
}
