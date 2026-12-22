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
        if (actorId == null || sessionId == null || answerVersionId == null || citationId == null) {
            throw QaAttachmentFailure.notFound();
        }
        QaViews.SessionSnapshot snapshot = reads.readOwnedSnapshot(actorId, sessionId, answerVersionId);
        if (!containsAssistantMessage(snapshot, answerVersionId)) {
            throw QaAttachmentFailure.notFound();
        }
        QaPorts.CitationRecord citation = requireCitation(citationId, answerVersionId);
        QaViews.OriginView origin = snapshot.origin();
        UUID courseId = origin == null ? null : origin.courseId();
        UUID sectionId = origin == null ? null : origin.sectionId();
        MaterialSourcePorts.OpenResult result = materials.openCitation(actorId, accessLevel,
                citation.materialId(), citation.materialVersionId(), citation.materialFileId(), courseId,
                sectionId, visitId, clock.instant());
        return withPdfPage(requireRedirect(result), firstUnitRef(citation), citation.fileNameSnapshot());
    }

    private static boolean containsAssistantMessage(QaViews.SessionSnapshot snapshot,
            UUID answerVersionId) {
        return snapshot != null && snapshot.messages() != null
                && snapshot.messages().stream().anyMatch(message ->
                        answerVersionId.equals(message.messageId())
                                && "ASSISTANT".equals(message.role()));
    }

    private QaPorts.CitationRecord requireCitation(UUID citationId, UUID answerVersionId) {
        QaPorts.CitationRecord citation = content.citation(citationId)
                .orElseThrow(QaAttachmentFailure::notFound);
        if (!answerVersionId.equals(citation.answerVersionId())
                || citation.materialId() == null || citation.materialVersionId() == null
                || citation.materialFileId() == null) {
            throw QaAttachmentFailure.notFound();
        }
        return citation;
    }

    private static String requireRedirect(MaterialSourcePorts.OpenResult result) {
        if (result == null) {
            throw QaAttachmentFailure.unavailable();
        }
        if ("VISIT_TARGET_CONFLICT".equals(result.failureCode())) {
            throw new QaAttachmentFailure(409, "VISIT_TARGET_CONFLICT",
                    "This visit already opened a different material target.");
        }
        if (result.unavailable()) {
            if ("STORAGE_UNAVAILABLE".equals(result.failureCode())) {
                throw QaAttachmentFailure.storageUnavailable();
            }
            throw QaAttachmentFailure.unavailable();
        }
        if (result.redirectUrl() == null || result.redirectUrl().isBlank()) {
            throw QaAttachmentFailure.sourceUnavailable();
        }
        return result.redirectUrl();
    }

    private static String firstUnitRef(QaPorts.CitationRecord citation) {
        QaPorts.Locator first = citation.locators() == null || citation.locators().isEmpty()
                ? null : citation.locators().getFirst();
        return first == null ? null : first.unitRef();
    }

    private static String withPdfPage(String url, String unitRef, String fileName) {
        if (unitRef == null || fileName == null || !fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")) {
            return url;
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(?:^|[/&?])p(?:age)?=(\\d+)(?:&|$)", java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(unitRef);
        if (!matcher.find()) {
            return url;
        }
        long page;
        try {
            page = Long.parseLong(matcher.group(1));
        } catch (NumberFormatException invalid) {
            return url;
        }
        if (page < 1) {
            return url;
        }
        int hash = url.indexOf('#');
        String base = hash >= 0 ? url.substring(0, hash) : url;
        String fragment = hash >= 0 ? url.substring(hash + 1) : "";
        String pageParam = "page=" + page;
        if (fragment.isBlank()) {
            return base + "#" + pageParam;
        }
        String replaced = fragment.replaceAll("(^|&)page=\\d+", "$1" + pageParam);
        if (!replaced.equals(fragment) || replaced.contains(pageParam)) {
            return base + "#" + replaced;
        }
        return base + "#" + fragment + "&" + pageParam;
    }
}
