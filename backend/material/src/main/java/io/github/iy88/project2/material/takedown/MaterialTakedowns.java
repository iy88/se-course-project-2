package io.github.iy88.project2.material.takedown;

import io.github.iy88.project2.core.recovery.RecoveryChange;
import io.github.iy88.project2.core.recovery.RecoveryChange.Action;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationEventPublisherAware;
import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.material.audit.MaterialChangeLogEntity;
import io.github.iy88.project2.material.audit.MaterialChangeLogRepository;
import io.github.iy88.project2.material.audit.MaterialChangeType;
import io.github.iy88.project2.material.kernel.MaterialAccounts;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialTakedownStatus;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.kernel.MaterialViews;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialObjectRepository;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Takedown requests. The material slice holds the material and target-version locks, then lets the
 * course slice recheck and lock its own courses inside the same transaction.
 */
@Service
public class MaterialTakedowns implements ApplicationEventPublisherAware {
    private ApplicationEventPublisher changesPublisher;

    @Override
    public void setApplicationEventPublisher(ApplicationEventPublisher publisher) {
        changesPublisher = publisher;
    }

    private void registerChange(RecoveryChange change) {
        if (changesPublisher != null) {
            changesPublisher.publishEvent(change);
        }
    }

    private final MaterialRepository materials;
    private final MaterialVersionRepository versions;
    private final MaterialTakedownRepository takedowns;
    private final MaterialChangeLogRepository changes;
    private final MaterialAccounts accounts;
    private final MaterialFileRepository files;
    private final MaterialObjectRepository objects;
    private final MaterialTasks tasks;
    private final CoursePorts courses;
    private final PublicationPort publications;

    public MaterialTakedowns(MaterialRepository materials, MaterialVersionRepository versions,
            MaterialTakedownRepository takedowns, MaterialChangeLogRepository changes, MaterialAccounts accounts,
            MaterialFileRepository files, MaterialObjectRepository objects, MaterialTasks tasks,
            CoursePorts courses, PublicationPort publications) {
        this.materials = materials;
        this.versions = versions;
        this.takedowns = takedowns;
        this.changes = changes;
        this.accounts = accounts;
        this.files = files;
        this.objects = objects;
        this.tasks = tasks;
        this.courses = courses;
        this.publications = publications;
    }

    @Transactional
    public MaterialViews.TakedownAccepted request(UUID actorId, boolean admin, UUID materialId, String reason,
            Instant now) {
        MaterialEntity material = materials.require(materialId, true);
        requireMaintainer(material, actorId, admin);
        if (reason == null || reason.isBlank()) {
            throw new MaterialFailure(400, "INVALID_REQUEST", "A takedown reason is required.");
        }
        MaterialVersionEntity available = versions.available(materialId, false)
                .orElseThrow(() -> MaterialFailure.conflict("MATERIAL_NOT_AVAILABLE",
                        "The material has no available version."));
        if (takedowns.open(materialId).isPresent()) {
            throw MaterialFailure.conflict("TAKEDOWN_REQUEST_EXISTS", "A takedown request is already open.");
        }
        var request = new MaterialTakedownEntity(UUID.randomUUID(), materialId, available.id(), actorId, reason, now);
        takedowns.persist(request);
        MaterialViews.TakedownImpact impact = impact(materialId, available);
        return new MaterialViews.TakedownAccepted(view(request), impact);
    }

    @Transactional(readOnly = true)
    public MaterialViews.TakedownImpact impact(UUID actorId, boolean admin, UUID materialId, UUID requestId) {
        MaterialEntity material = materials.require(materialId, false);
        requireMaintainer(material, actorId, admin);
        MaterialTakedownEntity request = takedowns.require(requestId, false);
        if (!request.materialId().equals(materialId)) {
            throw MaterialFailure.notFound("TAKEDOWN_REQUEST_NOT_FOUND", "Takedown request not found.");
        }
        MaterialVersionEntity target = versions.require(request.targetVersionId(), false);
        return impact(materialId, target);
    }

    /**
     * Confirms the impact snapshot. A changed target version is rebound and committed before the
     * conflict is reported, so the caller must confirm the new impact.
     */
    @Transactional(noRollbackFor = MaterialFailure.class)
    public MaterialViews.Takedown confirm(UUID actorId, boolean admin, UUID requestId, String fingerprint,
            Instant now) {
        MaterialTakedownEntity stub = takedowns.require(requestId, false);
        MaterialEntity material = materials.require(stub.materialId(), true);
        MaterialTakedownEntity request = takedowns.require(requestId, true);
        requireApplicant(request, actorId, admin);
        if (request.status() != MaterialTakedownStatus.OPEN) {
            throw MaterialFailure.conflict("TAKEDOWN_REQUEST_CLOSED", "The takedown request is closed.");
        }
        MaterialVersionEntity available = versions.available(material.id(), false).orElse(null);
        if (available != null && !available.id().equals(request.targetVersionId())) {
            request.rebindTarget(available.id());
            changes.persist(new MaterialChangeLogEntity(UUID.randomUUID(), material.id(),
                    MaterialChangeType.TAKEDOWN_TARGET_CHANGED, actorId, roleName(admin), null,
                    available.id().toString(), "Material target version changed.", now));
            throw MaterialFailure.conflict("TAKEDOWN_TARGET_CHANGED",
                    "The available version changed. Confirm the new impact.");
        }
        MaterialViews.TakedownImpact impact = impact(material.id(), versions.require(request.targetVersionId(),
                false));
        if (!impact.fingerprint().equals(fingerprint)) {
            throw MaterialFailure.conflict("IMPACT_CHANGED", "The takedown impact changed.");
        }
        request.confirm(fingerprint, toJson(impact), now);
        return view(request);
    }

    @Transactional
    public MaterialViews.TakedownDecided decide(UUID reviewerId, String reviewerRole, UUID requestId,
            String decision, String reason, String fingerprint, Instant now) {
        MaterialTakedownEntity stub = takedowns.require(requestId, false);
        MaterialEntity material = materials.require(stub.materialId(), true);
        MaterialTakedownEntity request = takedowns.require(requestId, true);
        if (request.status() != MaterialTakedownStatus.OPEN) {
            throw MaterialFailure.conflict("TAKEDOWN_REQUEST_CLOSED", "The takedown request is closed.");
        }
        List<MaterialViews.AffectedCourse> affected = List.of();
        if ("APPROVE".equals(decision)) {
            affected = approve(request, material, reviewerId, reviewerRole, reason, fingerprint, now);
        } else if ("REJECT".equals(decision)) {
            request.reject(reviewerId, reviewerRole, reason, now);
            releaseRestriction(material, reviewerId, roleName("ADMIN".equals(reviewerRole)), now);
        } else {
            throw new MaterialFailure(400, "INVALID_REQUEST", "Unknown takedown decision.");
        }
        return decidedView(request, affected);
    }

    private List<MaterialViews.AffectedCourse> approve(MaterialTakedownEntity request, MaterialEntity material,
            UUID reviewerId, String reviewerRole, String reason, String fingerprint, Instant now) {
        if (request.impactConfirmedVersionId() == null) {
            throw MaterialFailure.conflict("IMPACT_NOT_CONFIRMED", "Confirm the takedown impact first.");
        }
        if (!request.targetVersionId().equals(request.impactConfirmedVersionId())) {
            throw MaterialFailure.conflict("TAKEDOWN_TARGET_CHANGED", "The confirmed target version changed.");
        }
        MaterialVersionEntity target = versions.require(request.targetVersionId(), true);
        MaterialVersionEntity available = versions.available(material.id(), true).orElse(null);
        if (available == null || !available.id().equals(target.id())) {
            throw MaterialFailure.conflict("TAKEDOWN_TARGET_CHANGED", "The available version changed.");
        }
        if (request.impactFingerprint() == null || !request.impactFingerprint().equals(fingerprint)) {
            throw MaterialFailure.conflict("IMPACT_CHANGED", "The takedown impact changed.");
        }
        return applyDecision(request, material, target, reviewerId, reviewerRole, reason, fingerprint, now);
    }

    private List<MaterialViews.AffectedCourse> applyDecision(MaterialTakedownEntity request, MaterialEntity material,
            MaterialVersionEntity target, UUID reviewerId, String reviewerRole, String reason, String fingerprint,
            Instant now) {
        List<MaterialViews.AffectedCourse> affected = updateCourses(courses, material.id(), target.id(), fingerprint);
        long publishedEpoch = material.sourceRevision();
        enqueueIndexCleanupIfVerified(publications, material, target, publishedEpoch, now);
        MaterialVersionEntity candidate = versions.candidate(material.id(), true).orElse(null);
        if (candidate != null && candidate.status() == MaterialVersionStatus.APPROVED_PENDING_PUBLICATION) {
            enqueueIndexCleanupIfVerified(publications, material, candidate, publishedEpoch + 1, now);
        }
        registerChange(new RecoveryChange(UUID.randomUUID(), Action.TAKE_DOWN, reviewerId, material.id(),
                target.id(), publishedEpoch, now, new RecoveryChange.Decision(request.id(), reviewerRole,
                        reason, request.impactFingerprint(), candidate == null ? null : candidate.id(),
                        new RecoveryChange.RequestFacts(request.requestedBy(), request.reason(), request.createdAt(),
                                request.impactSnapshot(), request.impactConfirmedAt()))));
        target.offShelf(now);
        cleanupVersion(target.id(), now);
        UUID withdrawn = null;
        if (candidate != null) {
            candidate.withdraw("The material was taken down.", now);
            withdrawn = candidate.id();
            cleanupVersion(withdrawn, now);
        }
        request.approve(reviewerId, reviewerRole, reason, target.id(), withdrawn, now);
        material.advanceSourceRevision();
        publications.visibilityChanged();
        return affected;
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void restoreTakedown(RecoveryChange change) {
        var material = materials.require(change.target(), true);
        var decision = java.util.Objects.requireNonNull(change.decision(), "Missing takedown decision");
        var target = versions.available(material.id(), true).orElseThrow();
        if (!target.id().equals(change.child()) || material.sourceRevision() != change.revision()
                || !"ADMIN".equals(decision.reviewerRole()) || decision.fingerprint() == null) {
            throw new IllegalStateException("Material recovery decision mismatch");
        }
        var request = takedowns.find(decision.requestId(), true)
                .orElseGet(() -> restoreRequest(material, target, decision));
        if (!request.materialId().equals(material.id()) || !request.targetVersionId().equals(target.id())
                || request.status() != MaterialTakedownStatus.OPEN) {
            throw new IllegalStateException("Material recovery request mismatch");
        }
        restoreConfirmation(request, target, decision, change.occurredAt());
        // Preserve the signed-off snapshot, but recheck the bindings actually present at this restore point.
        var current = courses.takedownImpact(material.id(), target.id());
        applyDecision(request, material, target, change.actor(), decision.reviewerRole(), decision.reason(),
                current.fingerprint(), change.occurredAt());
    }

    private static void restoreConfirmation(MaterialTakedownEntity request, MaterialVersionEntity target,
            RecoveryChange.Decision decision, Instant approved) {
        var facts = decision.request();
        if (facts != null) {
            requireOriginalRequest(request, facts, approved);
            var previous = request.impactConfirmedAt();
            if (previous == null && request.impactConfirmedVersionId() == null) {
                request.confirm(decision.fingerprint(), facts.snapshot(), facts.confirmed());
            } else if (previous == null || !target.id().equals(request.impactConfirmedVersionId())
                    || previous.isAfter(facts.confirmed()) || previous.isBefore(facts.created())) {
                throw new IllegalStateException("Material recovery confirmation conflict");
            } else if (previous.isBefore(facts.confirmed())) {
                request.confirm(decision.fingerprint(), facts.snapshot(), facts.confirmed());
            }
        }
        if (!target.id().equals(request.impactConfirmedVersionId()) || request.impactConfirmedAt() == null
                || !decision.fingerprint().equals(request.impactFingerprint())) {
            throw new IllegalStateException("Material recovery confirmation mismatch");
        }
    }

    private static void requireOriginalRequest(MaterialTakedownEntity request, RecoveryChange.RequestFacts facts,
            Instant approved) {
        if (!request.requestedBy().equals(facts.requester()) || !request.reason().equals(facts.reason())
                || !request.createdAt().equals(facts.created()) || facts.snapshot() == null
                || facts.confirmed() == null || facts.confirmed().isBefore(facts.created())
                || facts.confirmed().isAfter(approved)) {
            throw new IllegalStateException("Material recovery request facts mismatch");
        }
    }

    private MaterialTakedownEntity restoreRequest(MaterialEntity material, MaterialVersionEntity target,
            RecoveryChange.Decision decision) {
        var facts = java.util.Objects.requireNonNull(decision.request(), "Missing original request");
        if (takedowns.open(material.id()).isPresent() || facts.snapshot() == null || facts.created() == null
                || facts.confirmed() == null || facts.confirmed().isBefore(facts.created())) {
            throw new IllegalStateException("Conflicting or incomplete takedown request");
        }
        var request = new MaterialTakedownEntity(decision.requestId(), material.id(), target.id(),
                facts.requester(), facts.reason(), facts.created());
        takedowns.persist(request);
        return request;
    }

    private void enqueueIndexCleanupIfVerified(PublicationPort port, MaterialEntity material,
            MaterialVersionEntity version, long publicationEpoch, Instant now) {
        String fingerprint = version.fileSetFingerprint();
        if (fingerprint == null || fingerprint.isBlank()) {
            throw MaterialFailure.conflict("MATERIAL_VERSION_UNFROZEN",
                    "The material version has no frozen source fingerprint.");
        }
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, material.id(), version.id(),
                publicationEpoch, version.indexInputDigest());
        Optional<PublicationPort.Receipt> locked = port.lockLatestReceipt(candidate);
        if (locked.isEmpty()) {
            return;
        }
        PublicationPort.Receipt receipt = locked.get();
        if (receipt.execution() == null || !candidate.equals(receipt.execution().candidate())
                || receipt.outcome() != PublicationPort.Outcome.VERIFIED || receipt.verification() == null) {
            return;
        }
        String scope = receipt.verification().indexScope();
        if (scope == null || scope.isBlank()) {
            return;
        }
        tasks.indexCleanup(new PublicationPort.RetiredScope(candidate, scope), now);
    }

    private void cleanupVersion(UUID versionId, Instant now) {
        files.active(versionId, true).ifPresent(file -> {
            if (file.objectId() == null) {
                return;
            }
            objects.find(file.objectId(), true).ifPresent(object -> {
                object.cleanupPending();
                tasks.cleanup(object.id(), object.objectKey(), now);
            });
        });
    }

    private List<MaterialViews.AffectedCourse> updateCourses(CoursePorts ports, UUID materialId, UUID versionId,
            String fingerprint) {
        CoursePorts.TakedownImpact applied = ports.recheckAndApplyTakedown(materialId, versionId, fingerprint);
        List<MaterialViews.AffectedCourse> affected = new ArrayList<>();
        for (CoursePorts.ActiveCourseIdentity course : applied.courses()) {
            affected.add(new MaterialViews.AffectedCourse(course.courseId(), ""));
        }
        return affected;
    }

    @Transactional
    public MaterialViews.Takedown withdraw(UUID actorId, boolean admin, UUID requestId, Instant now) {
        MaterialTakedownEntity stub = takedowns.require(requestId, false);
        MaterialEntity material = materials.require(stub.materialId(), true);
        MaterialTakedownEntity request = takedowns.require(requestId, true);
        requireApplicant(request, actorId, admin);
        if (request.status() != MaterialTakedownStatus.OPEN) {
            if (request.status() == MaterialTakedownStatus.WITHDRAWN) {
                return view(request);
            }
            throw MaterialFailure.conflict("TAKEDOWN_REQUEST_CLOSED", "The takedown request is closed.");
        }
        request.withdraw(now);
        releaseRestriction(material, actorId, roleName(admin), now);
        return view(request);
    }

    private void releaseRestriction(MaterialEntity material, UUID actorId, String role, Instant now) {
        if (!material.restrictNewBinding()) {
            return;
        }
        material.restrict(false);
        changes.persist(new MaterialChangeLogEntity(UUID.randomUUID(), material.id(),
                MaterialChangeType.RESTRICTION_AUTO_RELEASED, actorId, role, "true", "false",
                "Released when the takedown request closed.", now));
    }

    private MaterialViews.TakedownImpact impact(UUID materialId, MaterialVersionEntity target) {
        CoursePorts.TakedownImpact raw = courses.takedownImpact(materialId, target.id());
        CoursePorts.ActiveProjection projection = courses.activeProjection(List.of(), List.of(materialId));
        Map<UUID, List<MaterialViews.TakedownBinding>> bindings = new HashMap<>();
        for (CoursePorts.Binding binding : projection.bindings()) {
            if (!binding.materialId().equals(materialId)) {
                continue;
            }
            bindings.computeIfAbsent(binding.section().courseId(), key -> new ArrayList<>())
                    .add(new MaterialViews.TakedownBinding(binding.section().sectionId() == null
                            ? MaterialViews.TakedownTargetType.COURSE : MaterialViews.TakedownTargetType.SECTION,
                            binding.section().sectionId()));
        }
        List<MaterialViews.PublishedCourse> published = new ArrayList<>();
        for (CoursePorts.ActiveCourseIdentity course : raw.courses()) {
            published.add(new MaterialViews.PublishedCourse(course.courseId(), "",
                    course.contentId(), bindings.getOrDefault(course.courseId(), List.of())));
        }
        return new MaterialViews.TakedownImpact(raw.fingerprint(), target.id(), target.versionNo(), published,
                List.of(), Instant.now());
    }

    private static String toJson(MaterialViews.TakedownImpact impact) {
        StringBuilder builder = new StringBuilder("{\"fingerprint\":\"").append(impact.fingerprint())
                .append("\",\"targetVersionId\":\"").append(impact.targetVersionId()).append("\"}");
        return builder.toString();
    }

    private MaterialViews.Takedown view(MaterialTakedownEntity request) {
        return new MaterialViews.Takedown(request.id(), request.materialId(), request.targetVersionId(),
                request.status(), request.reason(), request.impactConfirmedVersionId(),
                request.impactConfirmedAt(), accounts.summary(request.reviewerId()), request.decisionReason(),
                request.decidedVersionId(), request.autoWithdrawnVersionId(), request.decidedAt());
    }

    private MaterialViews.TakedownDecided decidedView(MaterialTakedownEntity request,
            List<MaterialViews.AffectedCourse> affected) {
        return new MaterialViews.TakedownDecided(request.id(), request.materialId(), request.targetVersionId(),
                request.status(), request.reason(), request.impactConfirmedVersionId(),
                request.impactConfirmedAt(), accounts.summary(request.reviewerId()), request.decisionReason(),
                request.decidedVersionId(), request.autoWithdrawnVersionId(), request.decidedAt(), affected);
    }

    private static void requireMaintainer(MaterialEntity material, UUID actorId, boolean admin) {
        if (!admin && !material.currentMaintainerId().equals(actorId)) {
            throw MaterialFailure.forbidden("MATERIAL_NOT_MAINTAINED", "You do not maintain this material.");
        }
    }

    private static void requireApplicant(MaterialTakedownEntity request, UUID actorId, boolean admin) {
        if (!admin && !request.requestedBy().equals(actorId)) {
            throw MaterialFailure.forbidden("FORBIDDEN", "Only the applicant can manage this takedown request.");
        }
    }

    private static String roleName(boolean admin) {
        return admin ? "ADMIN" : "TEACHER";
    }
}
