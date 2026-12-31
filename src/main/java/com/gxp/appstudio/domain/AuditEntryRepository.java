package com.gxp.appstudio.domain;

import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AuditEntryRepository extends JpaRepository<AuditEntry, Long> {

    @Query(value = "select 1 from pg_advisory_xact_lock(727001)", nativeQuery = true)
    Integer lockChain();

    Optional<AuditEntry> findTopByOrderBySeqDesc();

    List<AuditEntry> findByReferenceOrderBySeqDesc(String reference);

    List<AuditEntry> findTop1000BySeqGreaterThanOrderBySeq(long seq);

    String FILTER = """
            (:app = '' or a.application_id = :app) and (:user = '' or a.user_id = :user) and (:action = '' or a.action = :action)
            and (:text = '' or a.reference ilike :text or a.action ilike :text or a.field ilike :text or a.new_value ilike :text)
            and a.at_ms >= :fromMs and a.at_ms < :toMs
            """;

    @Query(value = "select a.* from audit_entry a where " + AuditEntryRepository.FILTER + " order by a.seq desc", countQuery = "select count(*) from audit_entry a where " + AuditEntryRepository.FILTER, nativeQuery = true)
    Page<AuditEntry> search(@Param("app") String app, @Param("user") String user, @Param("action") String action, @Param("text") String text,
            @Param("fromMs") long fromMs, @Param("toMs") long toMs, Pageable page);

    @Query(value = "select distinct action from audit_entry order by action", nativeQuery = true)
    List<String> actions();
}
