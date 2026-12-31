package com.gxp.appstudio.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StudioDocumentRepository extends JpaRepository<StudioDocument, StudioDocument.Key> {

    List<StudioDocument> findByUserId(String userId);
}
