package com.gxp.appstudio.service;

import com.gxp.appstudio.common.ApiException;
import com.gxp.appstudio.common.PageResult;
import com.gxp.appstudio.domain.AuditEntry;
import com.gxp.appstudio.domain.AuditEntryRepository;
import com.gxp.appstudio.engine.Hashes;
import com.gxp.appstudio.engine.Values;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes the audit trail as a hash chain. The entry is part of the transaction of the change it describes:
 * either both are stored or neither is.
 */
@Service
public class AuditService {

    public static final String SYSTEM = "system";

    /** Details of an event. Empty text where a detail does not apply. */
    public record Event(String action, String application, String reference, String field, Object oldValue, Object newValue, String reason) {

        public static Event of(String action, String application, String reference) {
            return new Event(action, application, reference, "", "", "", "");
        }

        public Event field(String name) {
            return new Event(action, application, reference, name, oldValue, newValue, reason);
        }

        public Event change(Object from, Object to) {
            return new Event(action, application, reference, field, from, to, reason);
        }

        public Event why(String text) {
            return new Event(action, application, reference, field, oldValue, newValue, text == null ? "" : text);
        }
    }

    public record Check(boolean valid, long entries, long brokenAt) {
    }

    private final AuditEntryRepository entries;
    private final Clock clock;

    public AuditService(AuditEntryRepository entries, Clock clock) {
        this.entries = entries;
        this.clock = clock;
    }

    @Transactional
    public void log(String user, Event event) {
        entries.lockChain();
        AuditEntry last = entries.findTopByOrderBySeqDesc().orElse(null);
        AuditEntry entry = new AuditEntry();
        entry.seq = last == null ? 1 : last.seq + 1;
        entry.prevHash = last == null ? Hashes.FIRST : last.hash;
        entry.atMs = clock.millis();
        entry.userId = user;
        entry.action = event.action();
        entry.applicationId = event.application();
        entry.reference = event.reference();
        entry.field = event.field();
        entry.oldValue = Values.audit(event.oldValue());
        entry.newValue = Values.audit(event.newValue());
        entry.reason = event.reason();
        entry.hash = hash(entry);
        entries.save(entry);
    }

    /** Kept even though the refused request itself is rolled back. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void logDenied(String user, String request, String message) {
        log(user, Event.of("Access denied", "", request.length() > 200 ? request.substring(0, 200) : request).why(message));
    }

    private static String hash(AuditEntry entry) {
        return Hashes.audit(entry.prevHash, entry.seq, entry.atMs, entry.userId, entry.action, entry.applicationId, entry.reference, entry.field,
                entry.oldValue, entry.newValue, entry.reason);
    }

    @Transactional(readOnly = true)
    public PageResult<AuditEntry> search(String application, String user, String action, String text, LocalDate from, LocalDate to, int page, int size) {
        long start = from == null ? 0 : from.atStartOfDay(clock.getZone()).toInstant().toEpochMilli();
        long end = to == null ? Long.MAX_VALUE : to.plusDays(1).atStartOfDay(clock.getZone()).toInstant().toEpochMilli();
        if (end < start) {
            throw ApiException.invalid("The end date is before the start date.");
        }
        return PageResult.of(entries.search(application, user, action, PageResult.like(text), start, end, PageRequest.of(page, size)), entry -> entry);
    }

    @Transactional(readOnly = true)
    public List<AuditEntry> of(String reference) {
        return entries.findByReferenceOrderBySeqDesc(reference);
    }

    @Transactional(readOnly = true)
    public List<String> actions() {
        return entries.actions();
    }

    /** Recalculates the whole chain. A changed, missing or inserted entry is found. */
    @Transactional(readOnly = true)
    public Check verify() {
        String previous = Hashes.FIRST;
        long seq = 0;
        while (true) {
            List<AuditEntry> block = entries.findTop1000BySeqGreaterThanOrderBySeq(seq);
            if (block.isEmpty()) {
                return new Check(true, seq, 0);
            }
            for (AuditEntry entry : block) {
                if (entry.seq != seq + 1 || !entry.prevHash.equals(previous) || !hash(entry).equals(entry.hash)) {
                    return new Check(false, seq, seq + 1);
                }
                seq = entry.seq;
                previous = entry.hash;
            }
        }
    }
}
