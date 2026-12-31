package com.gxp.appstudio.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface SignatureRepository extends JpaRepository<Signature, String> {

    List<Signature> findByReferenceOrderBySignedAtMs(String reference);

    @Query(value = "select nextval('signature_seq')", nativeQuery = true)
    long nextNumber();
}
