package io.github.iy88.project2.qa;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Builds SessionSnapshot, list rows and navigation projections from persisted QA rows. */
@Service
class QaSnapshotAssembler {
    private static final int TITLE_CODE_POINTS = 60;

    private final QaRepository repo;
    private final QaPorts.ContentReader contentReader;
    private final QaPorts.UsageProjection usageProjection;
    private final QaPorts.ContextMeter contextMeter;
    private final QaPorts.Attachments attachments;

    @Autowired
    QaSnapshotAssembler(QaRepository repo, ObjectProvider<QaPorts.ContentReader> contentReaders,
            ObjectProvider<QaPorts.UsageProjection> usageProjections,
            ObjectProvider<QaPorts.ContextMeter> contextMeters,
            ObjectProvider<QaPorts.Attachments> attachments) {
        this(repo, contentReaders.getIfAvailable(), usageProjections.getIfAvailable(),
                contextMeters.getIfAvailable(), attachments.getIfAvailable());
    }

    QaSnapshotAssembler(QaRepository repo, QaPorts.ContentReader contentReader,
            QaPorts.UsageProjection usageProjection, QaPorts.ContextMeter contextMeter,
            QaPorts.Attachments attachments) {
        this.repo = repo;
        this.contentReader = contentReader;
        this.usageProjection = usageProjection;
        this.contextMeter = contextMeter;
        this.attachments = attachments;
    }

    QaViews.SessionSnapshot snapshot(QaSessionEntity session, UUID answerVersionId, UUID actorId) {
        QaPath path = pathFor(session, answerVersionId);
        Map<UUID, List<QaQuestionAttachmentEntity>> bindings = new HashMap<>();
        for (QaQuestionAttachmentEntity binding : repo.attachments(path.questionIds())) {
            bindings.computeIfAbsent(binding.questionVersionId, key -> new ArrayList<>()).add(binding);
        }
        Map<UUID, QaPorts.AttachmentRef> attachmentViews = readAttachments(actorId, session.id,
                bindings.values().stream().flatMap(List::stream)
                        .map(binding -> binding.attachmentId).toList(), false);
        Instant now = Instant.now();
        List<QaViews.MessageView> messages = new ArrayList<>();
        List<QaPorts.MessageRef> meterPath = new ArrayList<>();
        List<QaViews.CitationView> sourceSummaries = new ArrayList<>();
        for (QaPathEntry entry : path.entries()) {
            QaQuestionVersionEntity question = entry.question();
            QaAnswerVersionEntity answer = entry.answer();
            List<QaViews.AttachmentView> questionAttachments = attachmentsOf(
                    bindings.getOrDefault(question.id, List.of()), attachmentViews, now);
            messages.add(new QaViews.UserMessageView(question.id, question.parentAnswerId,
                    question.promptMarkdown, questionAttachments, question.createdAt));
            meterPath.add(QaPorts.MessageRef.user(question.id));
            List<QaViews.PartView> parts = parts(answer);
            QaViews.QueryTokenUsage usage = usageProjection == null ? null
                    : usageProjection.readAnswerUsage(answer.id);
            messages.add(new QaViews.AssistantMessageView(answer.id, question.id, answer.state,
                    parts, usage == null ? QaViews.QueryTokenUsage.unknown() : usage,
                    answer.createdAt, answer.endedAt, answer.failureCode));
            if ("COMPLETED".equals(answer.state)) {
                meterPath.add(QaPorts.MessageRef.assistant(answer.id));
            }
            sourceSummaries.addAll(citations(answer.id));
        }
        List<QaViews.SiblingNavigation> siblings = siblings(session.id, path.entries());
        QaViews.ContextUsage contextUsage = contextMeter == null
                ? QaViews.ContextUsage.unavailable()
                : contextMeter.measure(session.id, meterPath, null, List.of());
        if (contextUsage == null) {
            contextUsage = QaViews.ContextUsage.unavailable();
        }
        return new QaViews.SessionSnapshot(session.id, QaOriginCodec.decode(session),
                Long.toString(session.historyRevision), Long.toString(session.streamSeq),
                tailOf(session, path), activeGeneration(session), session.archivedAt,
                session.archiveReason, messages, sourceSummaries, contextUsage, siblings);
    }

    QaViews.SessionListItem listItem(QaSessionEntity session) {
        String title = title(session);
        return new QaViews.SessionListItem(session.id, title, QaOriginCodec.decode(session),
                session.lastActivityAt, activeGeneration(session), session.archivedAt);
    }

    QaViews.ActiveGenerationView activeGeneration(QaSessionEntity session) {
        if (session.activeAnswerId == null) {
            return null;
        }
        return repo.findAnswer(session.id, session.activeAnswerId)
                .filter(QaAnswerVersionEntity::processing)
                .map(answer -> new QaViews.ActiveGenerationView(answer.id, answer.state))
                .orElse(null);
    }

    List<QaPathEntry> pathEntries(QaSessionEntity session, UUID tailAnswerId, boolean strict) {
        return pathFor(session, tailAnswerId, strict).entries();
    }

    QaPorts.OriginSnapshot origin(QaSessionEntity session) {
        return QaOriginCodec.snapshot(QaOriginCodec.decode(session));
    }

    private QaPath pathFor(QaSessionEntity session, UUID requestedAnswerVersionId) {
        if (requestedAnswerVersionId == null) {
            return pathFor(session, session.activeAnswerId, false);
        }
        QaAnswerVersionEntity target = repo.findAnswerIncludingDeleted(session.id, requestedAnswerVersionId)
                .orElseThrow(QaFailure::notFound);
        if (target.deleted()) {
            throw QaFailure.notFound();
        }
        return pathFor(session, target.id, true);
    }

    private QaPath pathFor(QaSessionEntity session, UUID tailAnswerId, boolean strict) {
        List<QaPathEntry> reversed = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        UUID cursor = tailAnswerId;
        while (cursor != null) {
            if (!seen.add(cursor)) {
                throw new IllegalStateException("QA answer parent cycle detected");
            }
            QaAnswerVersionEntity answer = repo.findAnswerIncludingDeleted(session.id, cursor).orElse(null);
            if (answer == null || answer.deleted()) {
                if (strict) {
                    throw QaFailure.notFound();
                }
                break;
            }
            QaQuestionVersionEntity question = repo.findQuestionIncludingDeleted(session.id,
                    answer.questionVersionId).orElse(null);
            if (question == null || question.deleted()) {
                if (strict) {
                    throw QaFailure.notFound();
                }
                break;
            }
            reversed.add(new QaPathEntry(question, answer));
            cursor = question.parentAnswerId;
        }
        Collections.reverse(reversed);
        return new QaPath(reversed);
    }

    private UUID tailOf(QaSessionEntity session, QaPath path) {
        if (path.entries().isEmpty()) {
            return session.activeAnswerId == null ? null
                    : repo.findAnswer(session.id, session.activeAnswerId).map(answer -> answer.id).orElse(null);
        }
        return path.entries().getLast().answer().id;
    }

    private List<QaViews.PartView> parts(QaAnswerVersionEntity answer) {
        if (contentReader == null) {
            return List.of();
        }
        List<QaPorts.AnswerPart> parts = contentReader.parts(answer.id);
        if (parts == null) {
            return List.of();
        }
        return parts.stream()
                .map(part -> new QaViews.PartView(part.partId(), part.kind().name(),
                        part.markdown() == null ? "" : part.markdown(), part.citationIds()))
                .toList();
    }

    private List<QaViews.CitationView> citations(UUID answerVersionId) {
        if (contentReader == null) {
            return List.of();
        }
        List<QaPorts.CitationRecord> records = contentReader.citationsByAnswer(answerVersionId);
        if (records == null) {
            return List.of();
        }
        return records.stream().map(QaPorts.CitationRecord::view).toList();
    }

    private List<QaViews.SiblingNavigation> siblings(UUID sessionId,
            List<QaPathEntry> entries) {
        if (entries.isEmpty()) {
            return List.of();
        }
        Set<UUID> logicalIds = new LinkedHashSet<>();
        Set<UUID> questionVersionIds = new LinkedHashSet<>();
        for (QaPathEntry entry : entries) {
            logicalIds.add(entry.question().questionId);
            questionVersionIds.add(entry.question().id);
        }
        Map<UUID, List<QaQuestionVersionEntity>> questions =
                questionsByLogical(sessionId, logicalIds);
        Map<UUID, List<QaAnswerVersionEntity>> answers = liveAnswersByQuestion(questionVersionIds);
        Map<UUID, UUID> latestAnswers = latestAnswerByQuestion(questions.values());
        List<QaViews.SiblingNavigation> result = new ArrayList<>();
        for (QaPathEntry entry : entries) {
            addQuestionNavigation(result, entry, questions, latestAnswers);
            addAnswerNavigation(result, entry, answers);
        }
        return result;
    }

    private Map<UUID, List<QaQuestionVersionEntity>> questionsByLogical(UUID sessionId,
            Set<UUID> logicalIds) {
        Map<UUID, List<QaQuestionVersionEntity>> result = new LinkedHashMap<>();
        for (QaQuestionVersionEntity question : repo.questionsByLogicalIds(sessionId, logicalIds)) {
            result.computeIfAbsent(question.questionId, key -> new ArrayList<>()).add(question);
        }
        return result;
    }

    private Map<UUID, List<QaAnswerVersionEntity>> liveAnswersByQuestion(
            Set<UUID> questionVersionIds) {
        Map<UUID, List<QaAnswerVersionEntity>> result = new LinkedHashMap<>();
        for (QaAnswerVersionEntity answer : repo.answersByQuestionVersions(questionVersionIds)) {
            if (!answer.deleted()) {
                result.computeIfAbsent(answer.questionVersionId, key -> new ArrayList<>())
                        .add(answer);
            }
        }
        return result;
    }

    private Map<UUID, UUID> latestAnswerByQuestion(
            Collection<List<QaQuestionVersionEntity>> questionGroups) {
        Set<UUID> ids = new LinkedHashSet<>();
        for (List<QaQuestionVersionEntity> group : questionGroups) {
            for (QaQuestionVersionEntity question : group) {
                ids.add(question.id);
            }
        }
        Map<UUID, UUID> result = new HashMap<>();
        for (QaAnswerVersionEntity answer : repo.answersByQuestionVersions(ids)) {
            if (!answer.deleted()) {
                result.put(answer.questionVersionId, answer.id);
            }
        }
        return result;
    }

    private void addQuestionNavigation(List<QaViews.SiblingNavigation> result, QaPathEntry entry,
            Map<UUID, List<QaQuestionVersionEntity>> questions, Map<UUID, UUID> latestAnswers) {
        List<QaQuestionVersionEntity> siblings = questions.getOrDefault(
                entry.question().questionId, List.of());
        if (siblings.size() <= 1) {
            return;
        }
        List<UUID> ids = siblings.stream().map(item -> item.id).toList();
        List<UUID> answerIds = siblings.stream()
                .map(item -> latestAnswers.getOrDefault(item.id, item.id)).toList();
        result.add(new QaViews.SiblingNavigation(entry.question().id, ids,
                Math.max(0, ids.indexOf(entry.question().id)), answerIds));
    }

    private void addAnswerNavigation(List<QaViews.SiblingNavigation> result, QaPathEntry entry,
            Map<UUID, List<QaAnswerVersionEntity>> answers) {
        List<QaAnswerVersionEntity> siblings = answers.getOrDefault(entry.question().id,
                List.of());
        if (siblings.size() <= 1) {
            return;
        }
        List<UUID> ids = siblings.stream().map(item -> item.id).toList();
        result.add(new QaViews.SiblingNavigation(entry.answer().id, ids,
                Math.max(0, ids.indexOf(entry.answer().id)), ids));
    }

    private String title(QaSessionEntity session) {
        QaQuestionVersionEntity first = repo.firstQuestion(session.id).orElse(null);
        if (first == null) {
            return "新会话";
        }
        String plain = plainText(first.promptMarkdown);
        if (!plain.isBlank()) {
            return truncate(plain);
        }
        List<QaQuestionAttachmentEntity> bindings = repo.attachments(List.of(first.id));
        if (!bindings.isEmpty()) {
            QaPorts.AttachmentRef attachment = readAttachments(session.ownerId, session.id,
                    List.of(bindings.getFirst().attachmentId), false)
                    .get(bindings.getFirst().attachmentId);
            if (attachment != null && attachment.filename() != null
                    && !attachment.filename().isBlank()) {
                return truncate(plainText(attachment.filename()));
            }
        }
        return "新会话";
    }

    private Map<UUID, QaPorts.AttachmentRef> readAttachments(UUID actorId, UUID sessionId,
            Collection<UUID> attachmentIds, boolean strict) {
        if (attachmentIds.isEmpty()) {
            return Map.of();
        }
        if (attachments == null) {
            if (strict) {
                throw QaFailure.unavailable();
            }
            return Map.of();
        }
        List<QaPorts.AttachmentRef> refs = attachments.readForSnapshot(actorId, sessionId, attachmentIds);
        Map<UUID, QaPorts.AttachmentRef> result = new HashMap<>();
        if (refs != null) {
            for (QaPorts.AttachmentRef ref : refs) {
                result.put(ref.attachmentId(), ref);
            }
        }
        return result;
    }

    private List<QaViews.AttachmentView> attachmentsOf(List<QaQuestionAttachmentEntity> bindings,
            Map<UUID, QaPorts.AttachmentRef> views, Instant now) {
        if (bindings.isEmpty()) {
            return List.of();
        }
        List<QaViews.AttachmentView> result = new ArrayList<>();
        for (QaQuestionAttachmentEntity binding : bindings) {
            QaPorts.AttachmentRef ref = views.get(binding.attachmentId);
            if (ref == null) {
                result.add(new QaViews.AttachmentView(binding.attachmentId, "附件",
                        "application/octet-stream", 0, now, "EXPIRED"));
                continue;
            }
            boolean available = ref.available()
                    && (ref.expiresAt() == null || ref.expiresAt().isAfter(now));
            result.add(new QaViews.AttachmentView(ref.attachmentId(),
                    ref.filename() == null ? "附件" : ref.filename(),
                    ref.mediaType() == null ? "application/octet-stream" : ref.mediaType(),
                    ref.sizeBytes(), ref.expiresAt(), available ? "AVAILABLE" : "EXPIRED"));
        }
        return result;
    }

    static String plainText(String markdown) {
        if (markdown == null) {
            return "";
        }
        String text = markdown.replaceAll("(?s)```.*?```", " ");
        text = text.replaceAll("!\\[([^]]*)]\\([^)]*\\)", "$1");
        text = text.replaceAll("\\[([^]]*)]\\([^)]*\\)", "$1");
        text = text.replaceAll("<[^>]+>", " ");
        text = text.replaceAll("[`*_~>#]", " ");
        return text.replaceAll("\\s+", " ").strip();
    }

    private static String truncate(String text) {
        int codePoints = text.codePointCount(0, text.length());
        if (codePoints <= TITLE_CODE_POINTS) {
            return text;
        }
        int end = text.offsetByCodePoints(0, TITLE_CODE_POINTS);
        return text.substring(0, end);
    }

    record QaPathEntry(QaQuestionVersionEntity question, QaAnswerVersionEntity answer) { }

    record QaPath(List<QaPathEntry> entries) {
        List<UUID> questionIds() {
            return entries.stream().map(entry -> entry.question().id).toList();
        }

        List<UUID> answerIds() {
            return entries.stream().map(entry -> entry.answer().id).toList();
        }

        List<QaPorts.MessageRef> allRefs() {
            List<QaPorts.MessageRef> refs = new ArrayList<>();
            for (QaPathEntry entry : entries) {
                refs.add(QaPorts.MessageRef.user(entry.question().id));
                refs.add(QaPorts.MessageRef.assistant(entry.answer().id));
            }
            return refs;
        }
    }
}
