package io.github.iy88.project2.qa;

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
    private static final int PAGE_TURNS = 20;
    private static final int TITLE_CODE_POINTS = 60;

    private final QaRepository repo;
    private final QaPorts.ContentReader contentReader;
    private final QaPorts.UsageProjection usageProjection;
    private final QaPorts.ContextMeter contextMeter;
    private final QaPorts.Attachments attachments;
    private final QaPorts.GenerationOptionsReader generationOptionsReader;

    QaSnapshotAssembler(QaRepository repo, QaPorts.ContentReader contentReader,
            QaPorts.UsageProjection usageProjection, QaPorts.ContextMeter contextMeter,
            QaPorts.Attachments attachments,
            QaPorts.GenerationOptionsReader generationOptionsReader) {
        this.repo = Objects.requireNonNull(repo, "repo");
        this.contentReader = Objects.requireNonNull(contentReader, "contentReader");
        this.usageProjection = Objects.requireNonNull(usageProjection, "usageProjection");
        this.contextMeter = Objects.requireNonNull(contextMeter, "contextMeter");
        this.attachments = Objects.requireNonNull(attachments, "attachments");
        this.generationOptionsReader = Objects.requireNonNull(generationOptionsReader,
                "generationOptionsReader");
    }

    QaViews.SessionSnapshot snapshot(QaSessionEntity session, UUID answerVersionId, UUID actorId) {
        return snapshot(session, answerVersionId, actorId, null, null);
    }

    QaViews.SessionSnapshot snapshot(QaSessionEntity session, UUID answerVersionId, UUID actorId,
            UUID recoveryOperationId, String recoveryConfirmation) {
        UUID tail = answerVersionId == null ? session.activeAnswerId : answerVersionId;
        QaPath path = pathFor(session, tail, answerVersionId != null, PAGE_TURNS);
        return assemble(session, actorId, path, repo.attachments(path.questionIds()),
                recoveryOperationId, recoveryConfirmation);
    }

    /** The locked ASK plan and the new pair are the branch just persisted in this transaction. */
    QaViews.SessionSnapshot afterAsk(QaSessionEntity session, UUID actorId, List<QaPathEntry> previous,
            List<QaQuestionAttachmentEntity> historyBindings, QaPathEntry appended,
            List<QaQuestionAttachmentEntity> newBindings) {
        var entries = new ArrayList<>(previous.subList(Math.max(0, previous.size() - PAGE_TURNS + 1),
                previous.size()));
        entries.add(appended);
        QaPath path = new QaPath(entries);
        Set<UUID> visible = Set.copyOf(path.questionIds());
        List<QaQuestionAttachmentEntity> bindings = new ArrayList<>();
        for (var binding : historyBindings) {
            if (visible.contains(binding.questionVersionId)) {
                bindings.add(binding);
            }
        }
        bindings.addAll(newBindings);
        return assemble(session, actorId, path, bindings, null, null);
    }

    private QaViews.SessionSnapshot assemble(QaSessionEntity session, UUID actorId, QaPath path,
            List<QaQuestionAttachmentEntity> rows, UUID recoveryOperationId, String recoveryConfirmation) {
        Map<UUID, List<QaQuestionAttachmentEntity>> bindings = new HashMap<>();
        for (QaQuestionAttachmentEntity binding : rows) {
            bindings.computeIfAbsent(binding.questionVersionId, key -> new ArrayList<>()).add(binding);
        }
        Map<UUID, QaPorts.AttachmentRef> attachmentViews = readAttachments(actorId, session.id,
                bindings.values().stream().flatMap(List::stream)
                        .map(binding -> binding.attachmentId).toList());
        Instant now = Instant.now();
        Map<UUID, QaViews.GenerationOptionsView> optionsByAnswer = requireProjection(
                generationOptionsReader.readByAnswers(path.answerIds()));
        var contents = requireProjection(contentReader.contentByAnswer(path.answerIds()));
        var usages = requireProjection(usageProjection.usageByAnswer(path.answerIds()));
        List<QaViews.MessageView> messages = new ArrayList<>();
        List<QaPorts.MessageRef> meterPath = new ArrayList<>();
        for (QaPathEntry entry : path.entries()) {
            QaQuestionVersionEntity question = entry.question();
            QaAnswerVersionEntity answer = entry.answer();
            List<QaViews.AttachmentView> questionAttachments = attachmentsOf(
                    bindings.getOrDefault(question.id, List.of()), attachmentViews, now);
            messages.add(new QaViews.UserMessageView(question.id, question.parentAnswerId, "USER",
                    question.promptMarkdown, questionAttachments, question.createdAt));
            meterPath.add(QaPorts.MessageRef.user(question.id));
            QaPorts.AnswerContent content = requireProjection(contents.get(answer.id));
            QaViews.QueryTokenUsage usage = requireProjection(usages.get(answer.id));
            if ("COMPLETED".equals(answer.state) || "FAILED".equals(answer.state)) {
                usage = usage.terminal();
            }
            messages.add(new QaViews.AssistantMessageView(answer.id, question.id, "ASSISTANT",
                    answer.state, content.thinking(), content.content(), usage,
                    answer.createdAt, answer.endedAt, answer.failureCode,
                    requireProjection(optionsByAnswer.get(answer.id)),
                    answer.courseEvidence == null ? null : !"[]".equals(answer.courseEvidence)));
            if ("COMPLETED".equals(answer.state)) {
                meterPath.add(QaPorts.MessageRef.assistant(answer.id));
            }
        }
        List<QaViews.CitationView> sourceSummaries = requireProjection(contentReader.sourceSummaries(path.answerIds()));
        List<QaViews.SiblingNavigation> siblings = siblings(session.id, path.entries());
        QaViews.ContextUsage contextUsage = requireProjection(
                contextMeter.measure(session.id, meterPath, null, List.of()));
        return new QaViews.SessionSnapshot(session.id, QaOriginCodec.decode(session),
                Long.toString(session.historyRevision), Long.toString(session.streamSeq),
                tailOf(session, path), activeGeneration(session), session.archivedAt,
                session.archiveReason, messages, sourceSummaries, contextUsage, siblings,
                requireProjection(generationOptionsReader.capabilities()),
                recoveryOperationId, recoveryConfirmation, generatedTitle(session));
    }

    QaViews.SessionListItem listItem(QaRepository.SessionRow row) {
        QaSessionEntity session = row.session();
        var active = row.active() != null && row.active().processing()
                ? new QaViews.ActiveGenerationView(row.active().id, row.active().state) : null;
        return new QaViews.SessionListItem(session.id, title(session, row.first()), QaOriginCodec.decode(session),
                session.lastActivityAt, active, session.archivedAt);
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
        // Generation and dependency checks need the entire branch, independent of display paging.
        return pathFor(session, tailAnswerId, strict, Integer.MAX_VALUE).entries();
    }

    QaPorts.OriginSnapshot origin(QaSessionEntity session) {
        return QaOriginCodec.frozen(session);
    }

    private QaPath pathFor(QaSessionEntity session, UUID tailAnswerId, boolean strict, int maxTurns) {
        if (tailAnswerId == null) {
            return new QaPath(List.of());
        }
        List<QaPathEntry> reversed = new ArrayList<>(repo.branch(session.id, tailAnswerId, maxTurns));
        Set<UUID> seen = new HashSet<>();
        UUID cursor = tailAnswerId;
        for (QaPathEntry pair : reversed) {
            if (!pair.answer().id.equals(cursor) || !seen.add(cursor)) {
                throw new IllegalStateException("QA answer parent cycle or broken branch detected");
            }
            cursor = pair.question().parentAnswerId;
        }
        if (cursor != null && reversed.size() < maxTurns) {
            if (seen.contains(cursor)) {
                throw new IllegalStateException("QA answer parent cycle detected");
            }
            if (strict) {
                throw QaFailure.notFound();
            }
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

    private static <T> T requireProjection(T value) {
        if (value == null) {
            throw QaFailure.unavailable();
        }
        return value;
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
        for (var group : questions.values()) {
            group.forEach(question -> questionVersionIds.add(question.id));
        }
        // Both navigators use the same live versions, ordered by (versionNo, id).
        Map<UUID, List<QaAnswerVersionEntity>> answers = liveAnswersByQuestion(questionVersionIds);
        Map<UUID, UUID> latestAnswers = new HashMap<>();
        answers.forEach((questionId, versions) -> latestAnswers.put(questionId, versions.getLast().id));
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

    private String generatedTitle(QaSessionEntity session) {
        return session.generatedTitle != null && repo.firstQuestion(session.id)
                .filter(first -> first.id.equals(session.titleQuestionId)).isPresent()
                ? session.generatedTitle : null;
    }

    private String title(QaSessionEntity session, QaQuestionVersionEntity first) {
        if (first.id.equals(session.titleQuestionId) && session.generatedTitle != null) {
            return session.generatedTitle;
        }
        String plain = plainText(first.promptMarkdown);
        if (!plain.isBlank()) {
            return truncate(plain);
        }
        List<QaQuestionAttachmentEntity> bindings = repo.attachments(List.of(first.id));
        if (!bindings.isEmpty()) {
            QaPorts.AttachmentRef attachment = readAttachments(session.ownerId, session.id,
                    List.of(bindings.getFirst().attachmentId))
                    .get(bindings.getFirst().attachmentId);
            if (attachment != null && attachment.filename() != null
                    && !attachment.filename().isBlank()) {
                return truncate(plainText(attachment.filename()));
            }
        }
        return "新会话";
    }

    private Map<UUID, QaPorts.AttachmentRef> readAttachments(UUID actorId, UUID sessionId,
            Collection<UUID> attachmentIds) {
        if (attachmentIds.isEmpty()) {
            return Map.of();
        }
        List<QaPorts.AttachmentRef> refs = requireProjection(
                attachments.readForSnapshot(actorId, sessionId, attachmentIds));
        Map<UUID, QaPorts.AttachmentRef> result = new HashMap<>();
        for (QaPorts.AttachmentRef ref : refs) {
            result.put(ref.attachmentId(), ref);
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
                throw QaFailure.unavailable();
            }
            result.add(new QaViews.AttachmentView(ref.attachmentId(),
                    ref.filename() == null ? "附件" : ref.filename(),
                    ref.mediaType() == null ? "application/octet-stream" : ref.mediaType(),
                    ref.sizeBytes(), ref.expiresAt(), ref.availabilityAt(now)));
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
