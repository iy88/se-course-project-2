package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Component;

/**
 * Resolves feedback targets through the course and material evidence port. The client never
 * decides the label, ownership, related materials, or handler on its own.
 */
@Component
class FeedbackTargets {
    private static final String FALLBACK_ROLE = "teacher";
    private static final String ADMIN_ROLE = "admin";

    private final FeedbackPorts.TargetEvidence evidence;
    private final FeedbackActors actors;

    FeedbackTargets(FeedbackPorts.TargetEvidence evidence, FeedbackActors actors) {
        this.evidence = evidence;
        this.actors = actors;
    }

    FeedbackPorts.Evidence resolve(UUID actorId, FeedbackType type, UUID targetId, UUID courseId, UUID contentId,
            List<FeedbackPorts.RelatedMaterial> requestedMaterials) {
        return resolve(actorId, type, targetId, courseId, contentId, requestedMaterials, null);
    }

    FeedbackPorts.Evidence resolve(UUID actorId, FeedbackType type, UUID targetId, UUID courseId, UUID contentId,
            List<FeedbackPorts.RelatedMaterial> requestedMaterials, UUID materialOpenVisitId) {
        UUID course = type == FeedbackType.COURSE_METADATA ? targetId : courseId;
        var requested = new FeedbackPorts.Target(type.targetType(), targetId, course, contentId, materialOpenVisitId);
        FeedbackPorts.Evidence resolved;
        try {
            resolved = evidence.resolve(new CoursePorts.Subject(actorId), requested,
                    requestedMaterials == null ? List.of() : requestedMaterials);
        } catch (FeedbackFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw FeedbackFailure.unavailable();
        }
        if (resolved == null || resolved.target() == null || resolved.target().type() != type.targetType()
                || resolved.label() == null || resolved.label().isBlank()) {
            throw FeedbackFailure.targetNotFound();
        }
        return resolved;
    }

    List<FeedbackPorts.RelatedMaterial> requestedMaterials(FeedbackCommands.SubmitFeedback input) {
        if (input.relatedMaterials() == null) {
            return List.of();
        }
        return input.relatedMaterials().stream()
                .map(material -> new FeedbackPorts.RelatedMaterial(material.materialId(), material.materialVersionId()))
                .toList();
    }

    List<FeedbackViews.FeedbackRelatedMaterial> authorizedMaterials(FeedbackPorts.Evidence resolved) {
        if (resolved.authorizedMaterials() == null) {
            return List.of();
        }
        return resolved.authorizedMaterials().stream()
                .map(material -> new FeedbackViews.FeedbackRelatedMaterial(material.materialId(),
                        material.materialVersionId()))
                .sorted((left, right) -> left.materialId().compareTo(right.materialId()))
                .toList();
    }

    FeedbackViews.FeedbackAssignee maintainer(FeedbackPorts.Evidence resolved) {
        List<UUID> maintainers = resolved.currentMaintainerIds();
        if (maintainers == null || maintainers.isEmpty() || maintainers.getFirst() == null) {
            return null;
        }
        return actor(maintainers.getFirst(), FALLBACK_ROLE);
    }

    Optional<FeedbackViews.AssignmentCandidate> candidate(UUID accountId) {
        try {
            return actors.find(accountId)
                    .map(actor -> new FeedbackViews.AssignmentCandidate(accountId, actor.name(), actor.email()));
        } catch (RuntimeException failure) {
            throw FeedbackFailure.unavailable();
        }
    }

    FeedbackViews.FeedbackAssignee administrator(UUID accountId) {
        return actor(accountId, ADMIN_ROLE);
    }

    FeedbackViews.FeedbackAssignee actor(UUID accountId, String fallbackRole) {
        return actors.find(accountId)
                .map(actor -> new FeedbackViews.FeedbackAssignee(accountId, actor.name(), actor.role()))
                // The opaque account identifier is the only truthful label when the identity
                // directory has no record for an otherwise valid account.
                .orElseGet(() -> new FeedbackViews.FeedbackAssignee(accountId, accountId.toString(), fallbackRole));
    }

    String evidenceFingerprint(FeedbackType type, FeedbackPorts.Evidence resolved,
            List<FeedbackViews.FeedbackRelatedMaterial> materials) {
        FeedbackPorts.Target target = resolved.target();
        String materialScope = materials.stream()
                .map(material -> material.materialId() + ":" + material.materialVersionId())
                .reduce("", (left, right) -> left + "|" + right);
        return FeedbackDigests.sha256(type.wireValue() + "|" + target.type() + "|" + target.targetId() + "|"
                + target.courseId() + "|" + target.contentId() + materialScope);
    }

    String payloadHash(FeedbackType type, UUID targetId, String description, UUID courseId, UUID contentId,
            List<FeedbackCommands.RelatedMaterial> materials, UUID materialOpenVisitId) {
        String materialScope = materials == null ? "" : materials.stream()
                .map(material -> material.materialId() + ":" + material.materialVersionId()).sorted()
                .reduce("", (left, right) -> left + "|" + right);
        return FeedbackDigests.sha256(type.wireValue() + "|" + targetId + "|" + Objects.toString(courseId, "")
                + "|" + Objects.toString(contentId, "") + "|" + description + materialScope
                + (materialOpenVisitId == null ? "" : "|visit:" + materialOpenVisitId));
    }

    boolean isCurrentMaintainer(FeedbackPorts.Evidence resolved, UUID accountId) {
        List<UUID> maintainers = resolved.currentMaintainerIds();
        return maintainers != null && maintainers.contains(accountId);
    }

    /** Session access levels render with the role names used by the account identity contract. */
    static String roleOf(AccessLevel accessLevel) {
        return switch (accessLevel) {
            case ADMIN -> ADMIN_ROLE;
            case TEACHER -> FALLBACK_ROLE;
            // Pending teachers hold student capability until their application is approved.
            case STUDENT, PENDING_TEACHER -> "student";
        };
    }
}
