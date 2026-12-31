package com.gxp.appstudio.service;

import com.gxp.appstudio.domain.Signature;
import com.gxp.appstudio.domain.SignatureRepository;
import com.gxp.appstudio.domain.UserAccount;
import com.gxp.appstudio.engine.Hashes;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Electronic signatures: who, when and with what meaning, sealed together with a hash of the signed data. */
@Service
public class SignatureService {

    /** @param valid the seal still matches the stored signature */
    public record View(String id, String userId, String userName, String reference, String revision, String meaning, String comment, long signedAt,
            String dataHash, boolean valid) {
    }

    private final SignatureRepository signatures;
    private final AuditService audit;
    private final Clock clock;

    public SignatureService(SignatureRepository signatures, AuditService audit, Clock clock) {
        this.signatures = signatures;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public void sign(UserAccount user, String application, String reference, String revision, String meaning, String dataHash, String comment) {
        Signature signature = new Signature();
        signature.id = "SIG-%05d".formatted(signatures.nextNumber());
        signature.userId = user.id;
        signature.userName = user.name;
        signature.applicationId = application;
        signature.reference = reference;
        signature.revision = revision;
        signature.meaning = meaning;
        signature.dataHash = dataHash;
        signature.comment = comment;
        signature.signedAtMs = clock.millis();
        signature.seal = seal(signature);
        signatures.save(signature);
        audit.log(user.id, AuditService.Event.of("Electronic signature applied", application, reference).change("", meaning).why(comment));
    }

    private static String seal(Signature item) {
        return Hashes.signature(item.id, item.userId, item.userName, item.reference, item.revision, item.meaning, item.dataHash, item.comment, item.signedAtMs);
    }

    @Transactional(readOnly = true)
    public List<View> of(String reference) {
        return signatures.findByReferenceOrderBySignedAtMs(reference).stream().map(item -> new View(item.id, item.userId, item.userName, item.reference, item.revision,
                item.meaning, item.comment, item.signedAtMs, item.dataHash, seal(item).equals(item.seal))).toList();
    }
}
