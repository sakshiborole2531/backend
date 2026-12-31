package com.gxp.appstudio.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RecordHistoryRepository extends JpaRepository<RecordHistory, Long> {

    List<RecordHistory> findByRecordIdOrderById(String recordId);
}
