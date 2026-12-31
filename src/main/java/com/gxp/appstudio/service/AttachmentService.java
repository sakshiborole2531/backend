package com.gxp.appstudio.service;

import com.gxp.appstudio.common.ApiException;
import com.gxp.appstudio.config.AppStudioProperties;
import com.gxp.appstudio.domain.AppRecord;
import com.gxp.appstudio.domain.Attachment;
import com.gxp.appstudio.domain.AttachmentRepository;
import com.gxp.appstudio.engine.FormDefinition;
import com.gxp.appstudio.engine.Hashes;
import com.gxp.appstudio.engine.Values;
import com.gxp.appstudio.security.Actor;
import com.gxp.appstudio.service.AuditService.Event;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Files of records. A file belongs to the person who sent it until a record refers to it. */
@Service
public class AttachmentService {

    private final AttachmentRepository attachments;
    private final AuditService audit;
    private final Clock clock;
    private final AppStudioProperties properties;

    public AttachmentService(AttachmentRepository attachments, AuditService audit, Clock clock, AppStudioProperties properties) {
        this.attachments = attachments;
        this.audit = audit;
        this.clock = clock;
        this.properties = properties;
    }

    /** The value a file field stores. */
    @Transactional
    public Map<String, Object> store(Actor actor, String fileName, String contentType, byte[] content) {
        if (content.length == 0) {
            throw ApiException.invalid("The file is empty.");
        }
        if (content.length > properties.maxFileMb() * 1024L * 1024L) {
            throw ApiException.invalid("A file can have up to " + properties.maxFileMb() + " MB.");
        }
        Attachment item = new Attachment();
        item.id = UUID.randomUUID();
        String name = fileName == null ? "" : fileName.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}\"<>|:*?]", "_").strip();
        item.fileName = name.isEmpty() ? "file" : name.length() > 255 ? name.substring(name.length() - 255) : name;
        item.contentType = contentType == null || contentType.length() > 120 ? "application/octet-stream" : contentType;
        item.sizeBytes = content.length;
        item.sha256 = Hashes.sha256(content);
        item.content = content;
        item.uploadedBy = actor.id();
        item.uploadedAt = clock.instant();
        attachments.save(item);
        audit.log(actor.id(), Event.of("File uploaded", "", item.id.toString()).change("", reference(item)));
        return reference(item);
    }

    private static Map<String, Object> reference(Attachment item) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("id", item.id.toString());
        value.put("name", item.fileName);
        value.put("size", item.sizeBytes);
        value.put("sha256", item.sha256);
        return value;
    }

    /** Ties the files a record names to that record and replaces what was sent about them with the stored facts. */
    public void claim(AppRecord record, FormDefinition form, String user) {
        for (Map<String, Object> field : form.inputs()) {
            String type = FormDefinition.type(field);
            Object value = record.data.get(field.get("k"));
            if (!"file".equals(type) && !"image".equals(type) || !(value instanceof Map<?, ?> map) || map.get("id") == null) {
                continue;
            }
            Attachment item;
            try {
                item = attachments.findById(UUID.fromString(Values.text(map.get("id")))).orElseThrow(() -> ApiException.invalid("The file was not found. Attach it again."));
            } catch (IllegalArgumentException e) {
                throw ApiException.invalid("The file was not found. Attach it again.");
            }
            if (item.recordId == null && item.uploadedBy.equals(user)) {
                item.recordId = record.id;
                attachments.save(item);
            } else if (!record.id.equals(item.recordId)) {
                throw ApiException.invalid("The file belongs to another record.");
            }
            Map<String, Object> data = new LinkedHashMap<>(record.data);
            data.put(Values.text(field.get("k")), reference(item));
            record.data = data;
        }
    }

    @Transactional(readOnly = true)
    public Attachment get(UUID id) {
        return attachments.findById(id).orElseThrow(() -> ApiException.notFound("The file"));
    }
}
