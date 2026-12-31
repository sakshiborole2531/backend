package com.gxp.appstudio.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface RecordTaskRepository extends JpaRepository<RecordTask, Long> {

    List<RecordTask> findByStatusOrderByDueAt(String status);

    List<RecordTask> findByRecordIdOrderById(String recordId);

    List<RecordTask> findByRecordIdAndStatusOrderById(String recordId, String status);

    List<RecordTask> findByDecidedByOrderByDecidedAtDesc(String decidedBy);

    @Query(value = """
            select r.application_id, t.name, count(t.decided_at), avg(extract(epoch from (t.decided_at - t.created_at)) / 3600),
                   count(*) filter (where t.decided_at > t.due_at), count(*) filter (where t.status = 'Open' and t.due_at < now()), count(*) filter (where t.status = 'Open')
            from record_task t join app_record r on r.id = t.record_id where t.status <> 'Cancelled' and t.actor_type <> 'timer' group by 1, 2 order by 1, 2
            """, nativeQuery = true)
    List<Object[]> serviceTimes();
}
