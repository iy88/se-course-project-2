package io.github.iy88.project2.qa;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** QA-09 application-internal evidence binding and restricted reads for answer/citation feedback. */
@Service
public class QaFeedbackService implements QaPorts.FeedbackEvidencePort {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final QaRepository repo;
    private final QaPorts.ContentReader contentReader;
    private final QaPorts.FeedbackAuthorizer authorizer;

    @Autowired
    public QaFeedbackService(QaRepository repo,
            ObjectProvider<QaPorts.ContentReader> contentReader,
            ObjectProvider<QaPorts.FeedbackAuthorizer> authorizer) {
        this(repo, contentReader.getIfAvailable(), authorizer.getIfAvailable());
    }

    QaFeedbackService(QaRepository repo, QaPorts.ContentReader contentReader,
            QaPorts.FeedbackAuthorizer authorizer) {
        this.repo = repo;
        this.contentReader = contentReader;
        this.authorizer = authorizer;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public QaPorts.EvidenceBinding bindInTx(UUID feedbackId, UUID actorId, String targetType,
            UUID targetId) {
        validateBindingInputs(feedbackId, actorId, targetType, targetId);
        String type = targetType.trim().toLowerCase(Locale.ROOT);
        QaPorts.CitationRecord citationTarget = null;
        UUID answerId = targetId;
        if ("citation".equals(type)) {
            if (contentReader == null) {
                throw QaFailure.unavailable();
            }
            citationTarget = contentReader.citation(targetId).orElseThrow(QaFailure::notFound);
            answerId = citationTarget.answerVersionId();
        } else if (!"answer".equals(type)) {
            throw QaFailure.input("targetType");
        }
        Target target = lockAndValidateTarget(answerId, actorId);
        List<QaPorts.CitationRecord> citations = resolveCitations(type, answerId, citationTarget);
        List<UUID> citationIds = sortedIds(citations, QaPorts.CitationRecord::citationId);
        List<UUID> materialIds = sortedIds(citations, QaPorts.CitationRecord::materialId);
        String fingerprint = fingerprint(type, targetId, target.question().id, answerId,
                citationIds, materialIds);
        return persistOrReuse(feedbackId, target, answerId, citationIds, materialIds, fingerprint);
    }

    private void validateBindingInputs(UUID feedbackId, UUID actorId, String targetType,
            UUID targetId) {
        if (feedbackId == null) {
            throw QaFailure.input("feedbackId");
        }
        if (actorId == null) {
            throw QaFailure.input("actorId");
        }
        if (targetType == null || targetType.isBlank()) {
            throw QaFailure.input("targetType");
        }
        if (targetId == null) {
            throw QaFailure.input("targetId");
        }
    }

    private Target lockAndValidateTarget(UUID answerVersionId, UUID actorId) {
        UUID sessionId = repo.findAnswerSessionId(answerVersionId)
                .orElseThrow(QaFailure::notFound);
        QaSessionEntity session = repo.findSessionForUpdate(sessionId)
                .orElseThrow(QaFailure::notFound);
        if (!session.ownedBy(actorId)) {
            throw QaFailure.notFound();
        }
        if (session.deletedAt != null) {
            throw QaFailure.sessionDeleted();
        }
        QaAnswerVersionEntity answer = repo.findAnswerIncludingDeleted(session.id, answerVersionId)
                .filter(item -> !item.deleted()).orElseThrow(QaFailure::notFound);
        QaQuestionVersionEntity question = repo.findQuestionIncludingDeleted(session.id,
                answer.questionVersionId).filter(item -> !item.deleted())
                .orElseThrow(QaFailure::notFound);
        if (session.archivedAt != null) {
            throw new QaFailure(409, "SESSION_ARCHIVED", "会话已归档，仅可继续阅读。");
        }
        if (!answer.terminal()) {
            throw QaFailure.targetNotFeedbackable();
        }
        return new Target(session, question, answer);
    }

    private List<QaPorts.CitationRecord> resolveCitations(String type, UUID answerId,
            QaPorts.CitationRecord citationTarget) {
        if ("citation".equals(type)) {
            return List.of(citationTarget);
        }
        if (contentReader == null) {
            return List.of();
        }
        List<QaPorts.CitationRecord> citations = contentReader.citationsByAnswer(answerId);
        return citations == null ? List.of() : citations;
    }

    private static List<UUID> sortedIds(List<QaPorts.CitationRecord> citations,
            java.util.function.Function<QaPorts.CitationRecord, UUID> extractor) {
        return citations.stream().map(extractor).filter(Objects::nonNull).distinct().sorted().toList();
    }

    private QaPorts.EvidenceBinding persistOrReuse(UUID feedbackId, Target target, UUID answerId,
            List<UUID> citationIds, List<UUID> materialIds, String fingerprint) {
        var existing = repo.findEvidence(feedbackId);
        if (existing.isPresent()) {
            QaFeedbackEvidenceEntity row = existing.get();
            List<UUID> existingCitationIds = parseCitationIds(row.citationIds);
            if (!row.sessionId.equals(target.session().id)
                    || !row.questionVersionId.equals(target.question().id)
                    || !row.answerVersionId.equals(answerId)
                    || !Set.copyOf(existingCitationIds).equals(Set.copyOf(citationIds))) {
                throw new QaFailure(409, "FEEDBACK_EVIDENCE_CONFLICT", "反馈证据与已有绑定不一致。");
            }
            return new QaPorts.EvidenceBinding(fingerprint, target.question().id, answerId,
                    existingCitationIds, materialIds);
        }
        repo.addEvidence(QaFeedbackEvidenceEntity.create(feedbackId, target.session().id,
                target.question().id, answerId, encodeCitationIds(citationIds), Instant.now()));
        repo.flush();
        return new QaPorts.EvidenceBinding(fingerprint, target.question().id, answerId, citationIds,
                materialIds);
    }

    @Override
    @Transactional(readOnly = true)
    public QaViews.ReadOnlyEvidence readFeedbackEvidence(UUID feedbackId, UUID viewerId) {
        if (feedbackId == null) {
            throw QaFailure.input("feedbackId");
        }
        QaFeedbackEvidenceEntity evidence = repo.findEvidence(feedbackId)
                .orElseThrow(QaFailure::notFound);
        QaQuestionVersionEntity question = repo.findQuestionIncludingDeleted(evidence.sessionId,
                evidence.questionVersionId).orElseThrow(QaFailure::notFound);
        QaAnswerVersionEntity answer = repo.findAnswerIncludingDeleted(evidence.sessionId,
                evidence.answerVersionId).orElseThrow(QaFailure::notFound);
        boolean authorized = authorizer != null && viewerId != null
                && authorizer.canReadEvidence(feedbackId, viewerId);
        List<UUID> citationIds = parseCitationIds(evidence.citationIds);
        if (!authorized || contentReader == null) {
            return new QaViews.ReadOnlyEvidence(authorized, 1, question.id, answer.id, citationIds,
                    null, null, List.of());
        }
        List<QaViews.CitationView> citations = readCitations(citationIds);
        return new QaViews.ReadOnlyEvidence(true, 1, question.id, answer.id, citationIds,
                question.promptMarkdown, answerText(answer.id), citations);
    }

    private List<QaViews.CitationView> readCitations(List<UUID> citationIds) {
        List<QaPorts.CitationRecord> records = contentReader.citationsByIds(citationIds);
        if (records == null) {
            return List.of();
        }
        return records.stream().map(QaPorts.CitationRecord::view).toList();
    }

    private String answerText(UUID answerVersionId) {
        List<QaPorts.AnswerPart> parts = contentReader.parts(answerVersionId);
        if (parts == null) {
            return null;
        }
        return parts.stream().map(QaPorts.AnswerPart::markdown).filter(Objects::nonNull)
                .collect(Collectors.joining("\n\n"));
    }

    private static String fingerprint(String targetType, UUID targetId, UUID questionId,
            UUID answerId, List<UUID> citationIds, List<UUID> materialIds) {
        String canonical = targetType + "|" + targetId + "|" + questionId + "|" + answerId + "|"
                + citationIds + "|" + materialIds;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(
                    canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static String encodeCitationIds(List<UUID> citationIds) {
        List<String> values = citationIds.stream().map(UUID::toString).toList();
        try {
            return MAPPER.writeValueAsString(values);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Unable to encode citation ids", failure);
        }
    }

    private static List<UUID> parseCitationIds(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            String[] values = MAPPER.readValue(raw, String[].class);
            Set<UUID> ids = new LinkedHashSet<>();
            for (String value : values) {
                ids.add(UUID.fromString(value));
            }
            return new ArrayList<>(ids);
        } catch (JsonProcessingException | IllegalArgumentException failure) {
            throw new IllegalStateException("Unable to decode citation ids", failure);
        }
    }

    private record Target(QaSessionEntity session, QaQuestionVersionEntity question,
            QaAnswerVersionEntity answer) { }
}
