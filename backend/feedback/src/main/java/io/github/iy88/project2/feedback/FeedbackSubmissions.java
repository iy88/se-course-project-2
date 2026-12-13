package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

/** Submits feedback idempotently; the write itself commits in one transaction owned by the writer. */
@Service
public class FeedbackSubmissions {
    static final String NO_MAINTAINER = "NO_ELIGIBLE_MAINTAINER";
    private static final int DESCRIPTION_MAX_LENGTH = 2000;
    private static final int IDEMPOTENCY_KEY_MAX_LENGTH = 200;

    private final FeedbackSubmissionStore store;
    private final FeedbackSubmissionWriter writer;
    private final FeedbackTargets targets;

    public FeedbackSubmissions(FeedbackSubmissionStore store, FeedbackSubmissionWriter writer,
            FeedbackTargets targets) {
        this.store = store;
        this.writer = writer;
        this.targets = targets;
    }

    /**
     * Not transactional on purpose: a concurrent duplicate aborts the inserting transaction, so the
     * recovery read must open its own transaction.
     */
    public FeedbackViews.FeedbackSubmitResult submit(UUID actorId, AccessLevel accessLevel, String idempotencyKey,
            FeedbackCommands.SubmitFeedback input) {
        String key = requireIdempotencyKey(idempotencyKey);
        FeedbackDraft draft = parse(input);
        String payloadHash = targets.payloadHash(draft.type(), draft.targetId(), draft.description(),
                draft.courseId(), draft.contentId(), input.relatedMaterials());

        var earlier = store.findSubmission(actorId, key);
        if (earlier.isPresent()) {
            return replay(earlier.get(), payloadHash);
        }

        FeedbackPorts.Evidence evidence = targets.resolve(actorId, draft.type(), draft.targetId(), draft.courseId(),
                draft.contentId(), targets.requestedMaterials(input));
        List<FeedbackViews.FeedbackRelatedMaterial> materials = targets.authorizedMaterials(evidence);
        String fingerprint = targets.evidenceFingerprint(draft.type(), evidence, materials);
        try {
            return writer.create(actorId, accessLevel, key, payloadHash, draft, evidence, fingerprint, materials);
        } catch (DataIntegrityViolationException race) {
            return resolveRace(actorId, key, payloadHash, fingerprint, draft.type());
        }
    }

    private FeedbackViews.FeedbackSubmitResult resolveRace(UUID actorId, String key, String payloadHash,
            String fingerprint, FeedbackType type) {
        var stored = store.findSubmission(actorId, key).or(() -> store.findByBusinessKey(actorId, fingerprint, type));
        if (stored.isEmpty()) {
            throw new FeedbackFailure(409, "FEEDBACK_ALREADY_SUBMITTED", "你已提交过同一反馈，可查看原反馈记录。");
        }
        FeedbackEntity feedback = stored.get();
        if (key.equals(feedback.submissionIdempotencyKey())) {
            return replay(feedback, payloadHash);
        }
        throw FeedbackFailure.alreadySubmitted(feedback.id(), feedback.stage().wireValue());
    }

    private static String requireIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()
                || idempotencyKey.length() > IDEMPOTENCY_KEY_MAX_LENGTH) {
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

    private static FeedbackDraft parse(FeedbackCommands.SubmitFeedback input) {
        if (input == null) {
            throw FeedbackFailure.input("targetType");
        }
        FeedbackType type = FeedbackType.parse(input.targetType(), input.type());
        if (input.targetId() == null) {
            throw FeedbackFailure.input("targetId");
        }
        String description = description(input.description());
        requireContentTarget(type, input.contentId());
        requireCourseTarget(type, input.courseId());
        validateMaterials(type, input.relatedMaterials());
        return new FeedbackDraft(type, input.targetId(), description, input.courseId(), input.contentId());
    }

    private static String description(String raw) {
        String description = raw == null ? "" : raw.strip();
        if (description.isEmpty() || description.length() > DESCRIPTION_MAX_LENGTH) {
            throw FeedbackFailure.input("description");
        }
        return description;
    }

    private static void requireContentTarget(FeedbackType type, UUID contentId) {
        if (type != FeedbackType.MATERIAL_CONTENT && contentId == null) {
            throw FeedbackFailure.input("contentId");
        }
    }

    private static void requireCourseTarget(FeedbackType type, UUID courseId) {
        if ((type == FeedbackType.CHAPTER_METADATA || type == FeedbackType.SECTION_CONTENT) && courseId == null) {
            throw FeedbackFailure.input("courseId");
        }
    }

    private static void validateMaterials(FeedbackType type, List<FeedbackCommands.RelatedMaterial> materials) {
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
}
