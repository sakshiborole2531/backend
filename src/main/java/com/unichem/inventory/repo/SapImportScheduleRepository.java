package com.unichem.inventory.repo;

import com.unichem.inventory.domain.SapImportSchedule;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

public interface SapImportScheduleRepository extends JpaRepository<SapImportSchedule, Long> {
    List<SapImportSchedule> findBySchedulerConfigIdOrderByScheduleTimeAsc(Long schedulerConfigId);

    List<SapImportSchedule> findBySchedulerConfigIdAndEnabledTrueOrderByScheduleTimeAsc(Long schedulerConfigId);

    Optional<SapImportSchedule> findBySchedulerConfigIdAndScheduleTime(Long schedulerConfigId, LocalTime scheduleTime);
}
