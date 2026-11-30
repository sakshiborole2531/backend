package com.unichem.inventory.domain;

import jakarta.persistence.*;
import lombok.*;
import java.time.OffsetDateTime;

/** Metadata for the most recent committed inventory import. */
@Entity
@Table(name = "import_source")
@Getter @Setter @NoArgsConstructor
public class ImportSource {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Column(nullable = false, length = 200) private String source;
    @Column(name = "import_type", nullable = false, length = 60) private String importType;
    @Column(name = "file_name", nullable = false, length = 255) private String fileName;
    @Column(name = "imported_at", nullable = false) private OffsetDateTime importedAt = OffsetDateTime.now();
    @Column(name = "records_imported", nullable = false) private int recordsImported;
    @Column(name = "exceptions_generated", nullable = false) private int exceptionsGenerated;
    @Column(nullable = false, length = 20) private String status = "OK";
    @Column(name = "imported_by", length = 120) private String importedBy;
}
