package io.github.iy88.project2.qa.attachment;

import io.github.iy88.project2.qa.QaPorts;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Attachment reads and locking exposed to the QA session and generation slices. */
@Service
public class QaAttachmentPorts implements QaPorts.Attachments {
    private final QaAttachmentRepository attachments;
    private final Clock clock;
    private final int maxCount;
    private final QaAttachmentTasks tasks;

    public QaAttachmentPorts(QaAttachmentRepository attachments, Clock clock,
            @Value("${QA_ATTACHMENT_MAX_COUNT:5}") int maxCount) {
        this(attachments, clock, maxCount, null);
    }

    @Autowired
    public QaAttachmentPorts(QaAttachmentRepository attachments, Clock clock,
            @Value("${QA_ATTACHMENT_MAX_COUNT:5}") int maxCount, QaAttachmentTasks tasks) {
        if (maxCount < 1 || maxCount > 100) {
            throw new IllegalArgumentException("QA_ATTACHMENT_MAX_COUNT must be between 1 and 100.");
        }
        this.attachments = attachments;
        this.clock = clock;
        this.maxCount = maxCount;
        this.tasks = tasks;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void revokeForSessionInTx(UUID sessionId, Instant now) {
        if (sessionId == null || now == null) {
            throw QaAttachmentFailure.invalidRequest("Session attachment revocation is invalid.");
        }
        if (tasks == null) {
            throw QaAttachmentFailure.unavailable();
        }
        for (QaAttachmentEntity row : attachments.lockBySessionId(sessionId)) {
            if (row.objectMissingAt() != null) {
                continue;
            }
            row.revokeAt(now);
            attachments.save(row);
            tasks.cleanupAttachment(row.id(), row.expiresAt());
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<QaPorts.AttachmentRef> lockConfirmedInTx(UUID actorId, UUID sessionId, List<UUID> attachmentIds) {
        if (attachmentIds == null || attachmentIds.isEmpty()) {
            return List.of();
        }
        List<UUID> requested = validateIds(attachmentIds);
        if (requested.size() > maxCount) {
            throw QaAttachmentFailure.invalidRequest("Too many attachments were selected.");
        }
        List<QaAttachmentEntity> rows = attachments.lockOwned(sessionId, Set.copyOf(requested));
        if (rows.size() != requested.size()) {
            throw QaAttachmentFailure.notFound();
        }
        Instant now = clock.instant();
        Map<UUID, QaPorts.AttachmentRef> byId = new LinkedHashMap<>();
        for (QaAttachmentEntity row : rows) {
            byId.put(row.id(), ref(row, now));
        }
        List<QaPorts.AttachmentRef> ordered = new ArrayList<>(requested.size());
        for (UUID id : requested) {
            ordered.add(byId.get(id));
        }
        return ordered;
    }

    @Override
    @Transactional(readOnly = true)
    public List<QaPorts.AttachmentRef> readForSnapshot(UUID actorId, UUID sessionId,
            Collection<UUID> attachmentIds) {
        if (attachmentIds == null || attachmentIds.isEmpty()) {
            return List.of();
        }
        List<UUID> requested = validateIds(new ArrayList<>(attachmentIds));
        Instant now = clock.instant();
        Map<UUID, QaPorts.AttachmentRef> byId = new LinkedHashMap<>();
        for (QaAttachmentEntity row : attachments.findOwned(sessionId, Set.copyOf(requested))) {
            byId.put(row.id(), ref(row, now));
        }
        List<QaPorts.AttachmentRef> ordered = new ArrayList<>(requested.size());
        for (UUID id : requested) {
            QaPorts.AttachmentRef ref = byId.get(id);
            if (ref != null) {
                ordered.add(ref);
            }
        }
        return ordered;
    }

    private static List<UUID> validateIds(List<UUID> ids) {
        List<UUID> requested = new ArrayList<>(ids.size());
        Set<UUID> seen = new HashSet<>();
        for (UUID id : ids) {
            if (id == null || !seen.add(id)) {
                throw QaAttachmentFailure.invalidRequest("Attachment identifiers must be unique.");
            }
            requested.add(id);
        }
        return requested;
    }

    private static QaPorts.AttachmentRef ref(QaAttachmentEntity row, Instant now) {
        return new QaPorts.AttachmentRef(row.id(), row.filename(), row.mediaType(), row.sizeBytes(),
                row.expiresAt(), row.availableAt(now));
    }
}
