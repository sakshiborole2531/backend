package com.gxp.appstudio.domain;

import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AppRecordRepository extends JpaRepository<AppRecord, String> {

    String VISIBLE = """
            r.application_id = :app
            and (:form = '*' or r.form_id = :form)
            and (:status = '' or r.status = :status)
            and (:text = '' or r.id ilike :text or r.subject ilike :text or cast(r.data as text) ilike :text)
            and (r.created_by = :user or r.id in (:taskRecords)
                 or (:seeAll and (:scopeAll or (:scopePlant and r.plant in ('', :plant)) or (:scopeDept and r.department in ('', :department)))))
            """;

    /** Only records the person may see. The switches come from AccessPolicy. */
    @Query(value = "select r.* from app_record r where " + VISIBLE, countQuery = "select count(*) from app_record r where " + VISIBLE, nativeQuery = true)
    Page<AppRecord> search(@Param("app") String app, @Param("form") String form, @Param("status") String status, @Param("text") String text,
            @Param("user") String user, @Param("taskRecords") Collection<String> taskRecords, @Param("seeAll") boolean seeAll, @Param("scopeAll") boolean scopeAll,
            @Param("scopePlant") boolean scopePlant, @Param("plant") String plant, @Param("scopeDept") boolean scopeDept, @Param("department") String department, Pageable page);

    /** The next number of an application or form. Safe with parallel requests. */
    @Query(value = """
            with next as (insert into record_sequence (application_id, form_id, last_value) values (:app, :form, 1)
              on conflict (application_id, form_id) do update set last_value = record_sequence.last_value + 1 returning last_value)
            select last_value from next
            """, nativeQuery = true)
    long nextNumber(@Param("app") String app, @Param("form") String form);

    /** Serialises the check of an allocation, so two people cannot book the same line at the same moment. */
    @Query(value = "select 1 from pg_advisory_xact_lock(hashtext(:key))", nativeQuery = true)
    Integer lock(@Param("key") String key);

    @Query(value = """
            select r.id from app_record r where r.application_id = :app and r.form_id = :form and r.id <> :self
            and r.status not in ('Rejected', 'Withdrawn') and lower(r.data ->> :field) = lower(:value) order by r.id
            """, nativeQuery = true)
    List<String> withValue(@Param("app") String app, @Param("form") String form, @Param("self") String self, @Param("field") String field, @Param("value") String value);

    @Query(value = """
            select application_id, to_char(submitted_at at time zone :zone, 'YYYY-MM') as month, count(*), count(completed_at) filter (where status = 'Approved')
            from app_record where submitted_at is not null group by 1, 2 order by 1, 2
            """, nativeQuery = true)
    List<Object[]> throughput(@Param("zone") String zone);

    List<AppRecord> findByApplicationIdAndFormId(String applicationId, String formId);

    List<AppRecord> findByApplicationId(String applicationId);
}
