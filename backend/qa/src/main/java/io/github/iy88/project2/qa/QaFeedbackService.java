package io.github.iy88.project2.qa;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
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
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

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
            citationTarget = loadCitation(targetId);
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

    private QaPorts.CitationRecord loadCitation(UUID targetId) {
        if (contentReader == null) {
            throw QaFailure.unavailable();
        }
        try {
            Optional<QaPorts.CitationRecord> found = contentReader.citation(targetId);
            QaPorts.CitationRecord record = found == null ? null : found.orElse(null);
            if (record == null) {
                throw QaFailure.notFound();
            }
            if (!targetId.equals(record.citationId())) {
                throw QaFailure.notFound();
            }
            if (record.answerVersionId() == null || record.materialId() == null
                    || record.materialVersionId() == null || record.materialFileId() == null) {
                throw QaFailure.targetNotFeedbackable();
            }
            return record;
        } catch (QaFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw QaFailure.unavailable();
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
        if (session.archivedAt != null) {
            throw new QaFailure(409, "SESSION_ARCHIVED", "会话已归档，仅可继续阅读。");
        }
        QaAnswerVersionEntity answer = repo.findAnswerIncludingDeleted(session.id, answerVersionId)
                .filter(item -> !item.deleted()).orElseThrow(QaFailure::notFound);
        QaQuestionVersionEntity question = repo.findQuestionIncludingDeleted(session.id,
                answer.questionVersionId)
                .filter(item -> !item.deleted()).orElseThrow(QaFailure::notFound);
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
            throw QaFailure.unavailable();
        }
        List<QaPorts.CitationRecord> citations;
        try {
            citations = contentReader.citationsByAnswer(answerId);
        } catch (RuntimeException failure) {
            throw QaFailure.unavailable();
        }
        if (citations == null) {
            return List.of();
        }
        List<QaPorts.CitationRecord> valid = new ArrayList<>();
        Set<UUID> seen = new LinkedHashSet<>();
        for (QaPorts.CitationRecord citation : citations) {
            if (citation == null || citation.citationId() == null || citation.materialId() == null
                    || citation.materialVersionId() == null || citation.materialFileId() == null
                    || !answerId.equals(citation.answerVersionId())) {
                throw QaFailure.targetNotFeedbackable();
            }
            if (seen.add(citation.citationId())) {
                valid.add(citation);
            }
        }
        return valid;
    }

    private static List<UUID> sortedIds(List<QaPorts.CitationRecord> citations,
            Function<QaPorts.CitationRecord, UUID> extractor) {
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
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Optional<QaViews.OwnerFeedbackContext> ownerContext(UUID feedbackId, UUID ownerId) {
        if (ownerId == null || feedbackId == null) {
            return Optional.empty();
        }
        return repo.findEvidence(feedbackId).flatMap(binding -> repo.findSession(binding.sessionId)
                .filter(session -> session.ownedBy(ownerId) && session.deletedAt == null)
                .flatMap(session -> ownerContext(binding, session)));
    }

    // Retention for handlers does not restore deleted conversations to the owner.
    private Optional<QaViews.OwnerFeedbackContext> ownerContext(QaFeedbackEvidenceEntity binding,
            QaSessionEntity session) {
        var question = repo.findQuestion(session.id, binding.questionVersionId).filter(q -> !q.deleted());
        var answer = repo.findAnswerIncludingDeleted(session.id, binding.answerVersionId)
                .filter(a -> !a.deleted() && binding.questionVersionId.equals(a.questionVersionId));
        if (question.isEmpty() || answer.isEmpty()) {
            return Optional.empty();
        }
        var citations = readCitations(parseCitationIds(binding.citationIds), binding.answerVersionId)
                .stream().map(QaPorts.CitationRecord::view).toList();
        return Optional.of(new QaViews.OwnerFeedbackContext(session.id, QaOriginCodec.decode(session).titleSnapshots(),
                binding.questionVersionId, question.get().promptMarkdown, binding.answerVersionId,
                answer.get().versionNo, citations));
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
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
        boolean authorized;
        try {
            authorized = authorizer != null && viewerId != null
                    && authorizer.canReadEvidence(feedbackId, viewerId);
        } catch (RuntimeException failure) {
            throw QaFailure.unavailable();
        }
        List<UUID> citationIds = parseCitationIds(evidence.citationIds);
        if (!authorized) {
            return new QaViews.ReadOnlyEvidence(false, 0, null, null, List.of(), null, null, List.of());
        }
        if (contentReader == null) {
            throw QaFailure.unavailable();
        }
        QaPorts.AnswerContent answerContent = readAnswerContent(answer.id);
        List<QaPorts.CitationRecord> records = readCitations(citationIds, answer.id);
        List<UUID> presentIds = records.stream().map(QaPorts.CitationRecord::citationId).toList();
        Set<UUID> presentSet = new LinkedHashSet<>(presentIds);
        List<UUID> returnedCitationIds = citationIds.stream().filter(presentSet::contains).toList();
        List<QaViews.CitationView> citations = records.stream().map(QaPorts.CitationRecord::view).toList();
        return new QaViews.ReadOnlyEvidence(true, 1, question.id, answer.id, returnedCitationIds,
                question.promptMarkdown, answerContent.content(), citations);
    }

    private QaPorts.AnswerContent readAnswerContent(UUID answerVersionId) {
        try {
            QaPorts.AnswerContent content = contentReader.readAnswerContent(answerVersionId);
            if (content == null) {
                throw QaFailure.unavailable();
            }
            return content;
        } catch (QaFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw QaFailure.unavailable();
        }
    }

    private List<QaPorts.CitationRecord> readCitations(List<UUID> citationIds, UUID answerId) {
        if (citationIds.isEmpty()) {
            return List.of();
        }
        List<QaPorts.CitationRecord> records;
        try {
            records = contentReader.citationsByIds(citationIds);
        } catch (RuntimeException failure) {
            throw QaFailure.unavailable();
        }
        if (records == null) {
            return List.of();
        }
        Set<UUID> bound = new LinkedHashSet<>(citationIds);
        Set<UUID> seen = new LinkedHashSet<>();
        List<QaPorts.CitationRecord> valid = new ArrayList<>();
        for (QaPorts.CitationRecord record : records) {
            if (record == null || record.citationId() == null || !bound.contains(record.citationId())
                    || !seen.add(record.citationId())) {
                continue;
            }
            if (record.answerVersionId() == null || !answerId.equals(record.answerVersionId())
                    || record.materialId() == null || record.materialVersionId() == null
                    || record.materialFileId() == null) {
                throw QaFailure.unavailable();
            }
            valid.add(record);
        }
        return valid;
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
