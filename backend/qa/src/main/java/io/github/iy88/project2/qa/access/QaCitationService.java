package io.github.iy88.project2.qa.access;

import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import java.time.Clock;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** QA-08 exact historical citation authorization and open. */
@Service
public class QaCitationService {
    private final QaPorts.QaReadPort reads;
    private final QaPorts.ContentReader content;
    private final MaterialSourcePorts materials;
    private final Clock clock;

    @Autowired
    public QaCitationService(ObjectProvider<QaPorts.QaReadPort> reads, QaPorts.ContentReader content,
            MaterialSourcePorts materials, Clock clock) {
        this(reads.getIfAvailable(), content, materials, clock);
    }

    QaCitationService(QaPorts.QaReadPort reads, QaPorts.ContentReader content,
            MaterialSourcePorts materials, Clock clock) {
        this.reads = reads;
        this.content = content;
        this.materials = materials;
        this.clock = clock;
    }

    public String open(UUID actorId, AccessLevel accessLevel, UUID sessionId, UUID answerVersionId,
            UUID citationId, UUID visitId) {
        if (reads == null) {
            throw QaAttachmentFailure.unavailable();
        }
        if (answerVersionId == null || citationId == null) {
            throw QaAttachmentFailure.notFound();
        }
        QaViews.SessionSnapshot snapshot = reads.readOwnedSnapshot(actorId, sessionId, answerVersionId);
        if (snapshot == null || snapshot.messages().stream().noneMatch(message ->
                answerVersionId.equals(message.messageId()) && "ASSISTANT".equals(message.role()))) {
            throw QaAttachmentFailure.notFound();
        }
        QaPorts.CitationRecord citation = content.citation(citationId)
                .orElseThrow(QaAttachmentFailure::notFound);
        if (!answerVersionId.equals(citation.answerVersionId())) {
            throw QaAttachmentFailure.notFound();
        }
        QaViews.OriginView origin = snapshot.origin();
        UUID courseId = origin == null ? null : origin.courseId();
        UUID sectionId = origin == null ? null : origin.sectionId();
        MaterialSourcePorts.OpenResult result = materials.openCitation(actorId, accessLevel,
                citation.materialId(), citation.materialVersionId(), citation.materialFileId(), courseId,
                sectionId, visitId, clock.instant());
        if (result.unavailable()) {
            throw QaAttachmentFailure.unavailable();
        }
        if (result.redirectUrl() == null || result.redirectUrl().isBlank()) {
            throw QaAttachmentFailure.sourceUnavailable();
        }
        return result.redirectUrl();
    }
}
