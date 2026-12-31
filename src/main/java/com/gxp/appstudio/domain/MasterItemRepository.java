package com.gxp.appstudio.domain;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface MasterItemRepository extends JpaRepository<MasterItem, Long> {

    List<MasterItem> findByTypeOrderById(String type);

    Optional<MasterItem> findByTypeAndCode(String type, String code);

    @Query(value = "select type, count(*) from master_item group by type order by type", nativeQuery = true)
    List<Object[]> countByType();
}
