package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Submits feedback with the evidence snapshot, idempotent receipt, and handler assignment. */
@Service
public class FeedbackSubmissions {
    private static final int DESCRIPTION_MAX_LENGTH = 2000;
    private static final int IDEMPOTENCY_KEY_MAX_LENGTH = 200;
    private static final String NO_MAINTAINER = "NO_ELIGIBLE_MAINTAINER";

    private final FeedbackRepository feedbacks;
    private final FeedbackTargets targets;

    FeedbackSubmissions(FeedbackRepository feedbacks, FeedbackTargets targets) {
        this.feedbacks = feedbacks;
        this.targets = targets;
    }

    @Transactional
    public FeedbackViews.FeedbackSubmitResult submit(UUID actorId, AccessLevel accessLevel, String idempotencyKey,
            FeedbackCommands.SubmitFeedback input) {
        String key = requireIdempotencyKey(idempotencyKey);
        ParsedSubmission parsed = parse(input);
        String payloadHash = targets.payloadHash(parsed.type(), parsed.targetId(), parsed.description(),
                parsed.courseId(), parsed.contentId(), input.relatedMaterials());

        var earlier = feedbacks.findSubmission(actorId, key);
        if (earlier.isPresent()) {
            return replay(earlier.get(), payloadHash);
        }

        FeedbackPorts.Evidence evidence = targets.resolve(actorId, parsed.type(), parsed.targetId(),
                parsed.courseId(), parsed.contentId(), targets.requestedMaterials(input));
        List<FeedbackViews.FeedbackRelatedMaterial> materials = targets.authorizedMaterials(evidence);
        String fingerprint = targets.evidenceFingerprint(parsed.type(), evidence, materials);
        var duplicate = feedbacks.findByBusinessKey(actorId, fingerprint, parsed.type());
        if (duplicate.isPresent()) {
            throw FeedbackFailure.alreadySubmitted(duplicate.get().id(), duplicate.get().stage().wireValue());
        }

        FeedbackViews.FeedbackAssignee assignee = targets.maintainer(evidence);
        String transferReason = assignee == null ? NO_MAINTAINER : null;
        Instant now = Instant.now();
        var draft = new FeedbackEntity.Draft(actorId, evidence.target(), evidence.label(), evidence.fileId(),
                parsed.type(), parsed.description(), now);
        var feedback = FeedbackEntity.create(UUID.randomUUID(), draft, assignee, transferReason, fingerprint, key,
                payloadHash);
        try {
            feedbacks.add(feedback);
        } catch (DataIntegrityViolationException race) {
            return resolveRace(actorId, key, payloadHash, fingerprint, parsed.type());
        }
        feedbacks.addRelatedMaterials(feedback.id(), materials);
        feedbacks.addEvent(FeedbackEventEntity.record(feedback.id(), FeedbackEventEntity.Kind.SUBMITTED,
                targets.actor(actorId, FeedbackTargets.roleOf(accessLevel)), null, FeedbackStage.PENDING, null,
                feedback.revision(), now));
        return feedback.submissionReceipt();
    }

    private static String requireIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > IDEMPOTENCY_KEY_MAX_LENGTH) {
            throw new FeedbackFailure(400, "INVALID_REQUEST", "请提供 Idempotency-Key 请求头。",
                    Map.of("fields", List.of("Idempotency-Key")));
        }
        return idempotencyKey;
    }

    private static FeedbackViews.FeedbackSubmitResult replay(FeedbackEntity feedback, String payloadHash) {
        if (!Objects.equals(feedback.submissionPayloadHash(), payloadHash)) {
            throw new FeedbackFailure(409, "IDEMPOTENCY_KEY_REUSED", "该幂等键已用于其他反馈内容。",
                    Map.of("existingFeedbackId", feedback.id()));
        }
        return feedback.submissionReceipt();
    }

    private FeedbackViews.FeedbackSubmitResult resolveRace(UUID actorId, String key, String payloadHash,
            String fingerprint, FeedbackType type) {
        var stored = feedbacks.findSubmission(actorId, key)
                .or(() -> feedbacks.findByBusinessKey(actorId, fingerprint, type));
        if (stored.isEmpty()) {
            throw new FeedbackFailure(409, "FEEDBACK_ALREADY_SUBMITTED", "你已提交过同一反馈，可查看原反馈记录。");
        }
        FeedbackEntity feedback = stored.get();
        if (key.equals(feedback.submissionIdempotencyKey())) {
            return replay(feedback, payloadHash);
        }
        throw FeedbackFailure.alreadySubmitted(feedback.id(), feedback.stage().wireValue());
    }

    private static ParsedSubmission parse(FeedbackCommands.SubmitFeedback input) {
        if (input == null) {
            throw FeedbackFailure.input("targetType");
        }
        FeedbackType type = FeedbackType.parse(input.targetType(), input.type());
        if (input.targetId() == null) {
            throw FeedbackFailure.input("targetId");
        }
        String description = requireDescription(input.description());
        requireTargetContext(type, input);
        requireRelatedMaterials(type, input.relatedMaterials());
        return new ParsedSubmission(type, input.targetId(), description, input.courseId(), input.contentId());
    }

    private static String requireDescription(String raw) {
        String description = raw == null ? "" : raw.strip();
        if (description.isEmpty() || description.length() > DESCRIPTION_MAX_LENGTH) {
            throw FeedbackFailure.input("description");
        }
        return description;
    }

    private static void requireTargetContext(FeedbackType type, FeedbackCommands.SubmitFeedback input) {
        if (type != FeedbackType.MATERIAL_CONTENT && input.contentId() == null) {
            throw FeedbackFailure.input("contentId");
        }
        boolean needsCourse = type == FeedbackType.CHAPTER_METADATA || type == FeedbackType.SECTION_CONTENT;
        if (needsCourse && input.courseId() == null) {
            throw FeedbackFailure.input("courseId");
        }
    }

    private static void requireRelatedMaterials(FeedbackType type, List<FeedbackCommands.RelatedMaterial> materials) {
        if (materials == null) {
            return;
        }
        if (type == FeedbackType.MATERIAL_CONTENT && !materials.isEmpty()) {
            throw FeedbackFailure.input("relatedMaterials");
        }
        for (FeedbackCommands.RelatedMaterial material : materials) {
            if (material == null || material.materialId() == null || material.materialVersionId() == null) {
                throw FeedbackFailure.input("relatedMaterials");
            }
        }
    }

    private record ParsedSubmission(FeedbackType type, UUID targetId, String description, UUID courseId,
            UUID contentId) { }
}
