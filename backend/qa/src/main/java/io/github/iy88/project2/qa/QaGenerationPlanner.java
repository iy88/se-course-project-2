package io.github.iy88.project2.qa;

import io.github.iy88.project2.qa.QaSessionService.GenerationCommand;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Builds immutable acceptance plans. The same planner runs in the read-only preflight and again
 * under the locked transaction so path and dependency changes are detected before mutation.
 */
final class QaGenerationPlanner {
    private final QaRepository repo;
    private final QaSnapshotAssembler snapshots;

    QaGenerationPlanner(QaRepository repo, QaSnapshotAssembler snapshots) {
        this.repo = repo;
        this.snapshots = snapshots;
    }

    record AskPlan(String sync, String prompt, List<UUID> attachmentIds,
            List<QaPorts.MessageRef> historyRefs, QaPorts.DependencySet dependencySet) {
        List<UUID> lockedAttachmentIds() {
            return attachmentIds;
        }
    }

    record EditPlan(UUID questionId, int versionNo, UUID parentAnswerId, String prompt,
            boolean inheritAttachments, List<UUID> inheritedIds, List<UUID> pendingAttachmentIds,
            List<UUID> lockedAttachmentIds, List<QaPorts.MessageRef> historyRefs,
            QaPorts.DependencySet dependencySet) {
    }

    record RegeneratePlan(UUID questionId, int answerVersionNo, String prompt,
            List<UUID> targetAttachmentIds, List<QaPorts.MessageRef> historyRefs,
            QaPorts.DependencySet dependencySet) {
    }

    AskPlan planAsk(QaSessionEntity session, UUID actorId, GenerationCommand command) {
        if (command.base() == null) {
            throw QaFailure.input("base");
        }
        long baseRevision = parseRevision(command.base().historyRevision(),
                "base.historyRevision");
        UUID tail = command.base().tailAnswerVersionId();
        if (tail != null) {
            QaAnswerVersionEntity tailAnswer = repo.findAnswerIncludingDeleted(session.id, tail)
                    .orElseThrow(QaFailure::notFound);
            if (tailAnswer.deleted()) {
                throw QaFailure.historyChanged(snapshots.snapshot(session, null, actorId));
            }
        }
        String sync = baseRevision == session.historyRevision
                && Objects.equals(tail, session.activeAnswerId) ? "CURRENT" : "REFRESH_REQUIRED";
        String prompt = command.text() == null ? "" : command.text();
        List<UUID> attachmentIds = normalizeAttachmentIds(command.attachmentIds());
        if (prompt.isBlank() && attachmentIds.isEmpty()) {
            throw QaFailure.input("text");
        }
        List<QaSnapshotAssembler.QaPathEntry> activePath = snapshots.pathEntries(session,
                session.activeAnswerId, false);
        List<QaPorts.MessageRef> historyRefs = contextRefs(activePath);
        List<QaPorts.MessageRef> dependencyRefs = allRefs(activePath);
        Set<UUID> dependencyAttachments = new LinkedHashSet<>(
                boundAttachmentIds(session, activePath));
        QaPorts.DependencySet dependencySet = dependenciesWithSelection(actorId, session.id,
                dependencyRefs, dependencyAttachments, attachmentIds);
        return new AskPlan(sync, prompt, attachmentIds, historyRefs, dependencySet);
    }

    EditPlan planEdit(QaSessionEntity session, UUID actorId, GenerationCommand command) {
        if (command.targetMessageId() == null) {
            throw QaFailure.input("targetMessageId");
        }
        String prompt = command.text() == null ? "" : command.text();
        if (prompt.isBlank()) {
            throw QaFailure.input("text");
        }
        QaQuestionVersionEntity target = repo.findQuestionIncludingDeleted(session.id,
                command.targetMessageId()).orElse(null);
        if (target == null) {
            if (repo.findAnswerIncludingDeleted(session.id, command.targetMessageId()).isPresent()) {
                throw invalidTarget("目标消息不可编辑。");
            }
            throw QaFailure.notFound();
        }
        if (target.deleted()) {
            throw QaFailure.notFound();
        }
        List<QaSnapshotAssembler.QaPathEntry> ancestors = ancestorsBefore(session, target);
        List<UUID> inheritedIds = repo.attachments(List.of(target.id)).stream()
                .map(binding -> binding.attachmentId).toList();
        boolean inheritAttachments = command.attachmentIds() == null;
        List<UUID> lockedAttachmentIds = inheritAttachments ? List.of()
                : normalizeAttachmentIds(command.attachmentIds());
        List<UUID> pendingAttachmentIds = inheritAttachments ? inheritedIds
                : lockedAttachmentIds;
        List<QaPorts.MessageRef> historyRefs = contextRefs(ancestors);
        List<QaPorts.MessageRef> dependencyRefs = new ArrayList<>(allRefs(ancestors));
        dependencyRefs.add(QaPorts.MessageRef.user(target.id));
        for (QaAnswerVersionEntity answer : repo.answersByQuestion(target.id)) {
            dependencyRefs.add(QaPorts.MessageRef.assistant(answer.id));
        }
        Set<UUID> dependencyAttachments = new LinkedHashSet<>(
                boundAttachmentIds(session, ancestors));
        dependencyAttachments.addAll(inheritedIds);
        QaPorts.DependencySet dependencySet = dependenciesWithSelection(actorId, session.id,
                dependencyRefs, dependencyAttachments, lockedAttachmentIds);
        int versionNo = repo.maxQuestionVersionNo(session.id, target.questionId) + 1;
        return new EditPlan(target.questionId, versionNo, target.parentAnswerId, prompt,
                inheritAttachments, inheritedIds, pendingAttachmentIds, lockedAttachmentIds,
                historyRefs, dependencySet);
    }

    private static QaPorts.DependencySet dependenciesWithSelection(UUID actorId, UUID sessionId,
            List<QaPorts.MessageRef> path, Set<UUID> attachments, List<UUID> selected) {
        Set<UUID> newlySelected = new LinkedHashSet<>(selected);
        newlySelected.removeAll(attachments);
        attachments.addAll(newlySelected);
        return new QaPorts.DependencySet(actorId, sessionId, path, attachments, newlySelected);
    }

    RegeneratePlan planRegenerate(QaSessionEntity session, UUID actorId,
            GenerationCommand command) {
        if (command.targetMessageId() == null) {
            throw QaFailure.input("targetMessageId");
        }
        if (command.text() != null || command.attachmentIds() != null) {
            throw QaFailure.input("targetMessageId");
        }
        QaAnswerVersionEntity targetAnswer = repo.findAnswerIncludingDeleted(session.id,
                command.targetMessageId()).orElse(null);
        if (targetAnswer == null) {
            if (repo.findQuestionIncludingDeleted(session.id, command.targetMessageId())
                    .isPresent()) {
                throw invalidTarget("目标消息不可重新生成。");
            }
            throw QaFailure.notFound();
        }
        if (targetAnswer.deleted()) {
            throw QaFailure.notFound();
        }
        if (!targetAnswer.terminal()) {
            throw invalidTarget("目标回答尚未结束。");
        }
        QaQuestionVersionEntity targetQuestion = repo.findQuestionIncludingDeleted(session.id,
                targetAnswer.questionVersionId).filter(item -> !item.deleted())
                .orElseThrow(QaFailure::notFound);
        List<QaSnapshotAssembler.QaPathEntry> ancestors = ancestorsBefore(session, targetQuestion);
        List<UUID> targetAttachmentIds = repo.attachments(List.of(targetQuestion.id)).stream()
                .map(binding -> binding.attachmentId).toList();
        List<QaPorts.MessageRef> historyRefs = contextRefs(ancestors);
        List<QaPorts.MessageRef> dependencyRefs = new ArrayList<>(allRefs(ancestors));
        dependencyRefs.add(QaPorts.MessageRef.user(targetQuestion.id));
        dependencyRefs.add(QaPorts.MessageRef.assistant(targetAnswer.id));
        Set<UUID> dependencyAttachments = new LinkedHashSet<>(
                boundAttachmentIds(session, ancestors));
        dependencyAttachments.addAll(targetAttachmentIds);
        QaPorts.DependencySet dependencySet = new QaPorts.DependencySet(actorId, session.id,
                dependencyRefs, dependencyAttachments);
        int answerVersionNo = repo.maxAnswerVersionNo(targetQuestion.id) + 1;
        return new RegeneratePlan(targetQuestion.id, answerVersionNo,
                targetQuestion.promptMarkdown, targetAttachmentIds, historyRefs, dependencySet);
    }

    private static QaFailure invalidTarget(String message) {
        return new QaFailure(422, "INVALID_REQUEST", message,
                Map.of("fields", List.of("targetMessageId")));
    }

    private List<QaSnapshotAssembler.QaPathEntry> ancestorsBefore(QaSessionEntity session,
            QaQuestionVersionEntity question) {
        List<QaSnapshotAssembler.QaPathEntry> reversed = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        UUID cursor = question.parentAnswerId;
        while (cursor != null) {
            if (!seen.add(cursor)) {
                throw new IllegalStateException("QA question parent cycle detected");
            }
            QaAnswerVersionEntity answer = repo.findAnswerIncludingDeleted(session.id, cursor)
                    .filter(item -> !item.deleted()).orElseThrow(QaFailure::notFound);
            QaQuestionVersionEntity parent = repo.findQuestionIncludingDeleted(session.id,
                    answer.questionVersionId).filter(item -> !item.deleted())
                    .orElseThrow(QaFailure::notFound);
            reversed.add(new QaSnapshotAssembler.QaPathEntry(parent, answer));
            cursor = parent.parentAnswerId;
        }
        List<QaSnapshotAssembler.QaPathEntry> result = new ArrayList<>(reversed);
        Collections.reverse(result);
        return result;
    }

    private List<QaPorts.MessageRef> contextRefs(List<QaSnapshotAssembler.QaPathEntry> path) {
        List<QaPorts.MessageRef> refs = new ArrayList<>();
        for (QaSnapshotAssembler.QaPathEntry entry : path) {
            refs.add(QaPorts.MessageRef.user(entry.question().id));
            if ("COMPLETED".equals(entry.answer().state)) {
                refs.add(QaPorts.MessageRef.assistant(entry.answer().id));
            }
        }
        return refs;
    }

    private List<QaPorts.MessageRef> allRefs(List<QaSnapshotAssembler.QaPathEntry> path) {
        List<QaPorts.MessageRef> refs = new ArrayList<>();
        for (QaSnapshotAssembler.QaPathEntry entry : path) {
            refs.add(QaPorts.MessageRef.user(entry.question().id));
            refs.add(QaPorts.MessageRef.assistant(entry.answer().id));
        }
        return refs;
    }

    private Set<UUID> boundAttachmentIds(QaSessionEntity session,
            List<QaSnapshotAssembler.QaPathEntry> path) {
        Set<UUID> ids = new LinkedHashSet<>();
        List<UUID> questionIds = path.stream().map(entry -> entry.question().id).toList();
        for (QaQuestionAttachmentEntity binding : repo.attachments(questionIds)) {
            ids.add(binding.attachmentId);
        }
        return ids;
    }

    private List<UUID> normalizeAttachmentIds(List<UUID> raw) {
        if (raw == null) {
            return List.of();
        }
        List<UUID> result = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        for (UUID id : raw) {
            if (id == null || !seen.add(id)) {
                throw QaFailure.input("attachmentIds");
            }
            result.add(id);
        }
        return result;
    }

    private static long parseRevision(String raw, String field) {
        if (raw == null || !raw.matches("[0-9]{1,18}")) {
            throw QaFailure.input(field);
        }
        return Long.parseLong(raw);
    }
}
