package io.github.iy88.project2.course;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Applies a verified course publication: directory locks, material lock recheck, course lock,
 * pointer switch, snapshot and directory activation. The workflow owns verification and calls this port.
 */
@Service
public class CoursePublicationService extends CourseSupport {
    private final PublicationPort publications;
    private final MaterialPorts.CourseActivation activations;
    private final CourseIndexOutbox indexOutbox;

    public CoursePublicationService(CourseRepository repo, CourseAccountNames accountNames, MaterialPorts materials,
            PublicationPort publications, MaterialPorts.CourseActivation activations,
            CourseIndexOutbox indexOutbox) {
        super(repo, accountNames, materials);
        this.publications = publications;
        this.activations = activations;
        this.indexOutbox = indexOutbox;
    }

    @Transactional
    public void applyReceipt(PublicationPort.ExecutionKey execution) {
        PublicationPort.Candidate candidate = execution.candidate();
        if (candidate.kind() != PublicationPort.Kind.COURSE) {
            return;
        }
        if (jointContext(candidate.candidateId()) != null) {
            reconcileJointCandidate(candidate);
            return;
        }
        Optional<PublicationPort.Receipt> receipt = publications.lockCurrentReceipt(execution);
        if (receipt.isEmpty()) {
            receipt = publications.lockLatestReceipt(candidate);
        }
        if (receipt.isEmpty()) {
            return;
        }
        applyLockedReceipt(candidate, receipt.get());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean applyLatestReceipt(PublicationPort.Candidate candidate) {
        if (candidate == null || candidate.kind() != PublicationPort.Kind.COURSE) {
            return false;
        }
        CoursePublicationEntity publication = repo.publication(candidate.candidateId()).orElse(null);
        if (publication == null || !"PENDING".equals(publication.status)
                || !matchesPublication(publication, candidate)) {
            return false;
        }
        publication.receiptCheckedAt = Instant.now();
        JointContext joint = jointContext(candidate.candidateId());
        if (joint != null) {
            return reconcileJoint(candidate, publication, joint);
        }
        return applyLatestLocked(candidate);
    }

    @Transactional
    public boolean applyLatestReceipt(UUID contentId) {
        CoursePublicationEntity publication = repo.publication(contentId).orElse(null);
        if (publication == null || !"PENDING".equals(publication.status)) {
            return false;
        }
        publication.receiptCheckedAt = Instant.now();
        JointContext joint = jointContext(contentId);
        if (joint != null) {
            return reconcileJoint(candidateFor(publication), publication, joint);
        }
        return applyLatestLocked(candidateFor(publication));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean reconcileJointByMaterialVersion(UUID materialVersionId) {
        CourseReviewRequestEntity request = repo.requestByMaterialVersionId(materialVersionId).orElse(null);
        if (request == null || request.publicationContentId == null) {
            return false;
        }
        CoursePublicationEntity publication = repo.publication(request.publicationContentId).orElse(null);
        if (publication == null || !"PENDING".equals(publication.status)) {
            return false;
        }
        JointContext joint = jointContext(publication.contentId);
        if (joint == null) {
            return false;
        }
        publication.receiptCheckedAt = Instant.now();
        return reconcileJoint(candidateFor(publication), publication, joint);
    }

    @Transactional
    public boolean settleJointConflictByMaterialVersion(UUID materialVersionId, String failureCode) {
        CourseReviewRequestEntity request = repo.requestByMaterialVersionId(materialVersionId).orElse(null);
        if (request == null || request.publicationContentId == null) {
            return false;
        }
        CoursePublicationEntity publication = repo.publication(request.publicationContentId).orElse(null);
        if (publication == null) {
            return false;
        }
        return settleActivationConflict(candidateFor(publication), failureCode);
    }

    @Transactional(readOnly = true)
    public List<PublicationPort.Candidate> pendingReceiptCandidates(int limit) {
        if (limit < 1 || limit > 1000) {
            throw new IllegalArgumentException("Receipt scan limit must be between 1 and 1000");
        }
        List<PublicationPort.Candidate> candidates = new ArrayList<>();
        for (CoursePublicationEntity publication : repo.pendingPublicationsForReceipt(limit)) {
            candidates.add(candidateFor(publication));
        }
        return candidates;
    }

    @Transactional
    public boolean settleActivationConflict(PublicationPort.Candidate candidate, String failureCode) {
        if (candidate == null || candidate.kind() != PublicationPort.Kind.COURSE) {
            return false;
        }
        CoursePublicationEntity publication = repo.publication(candidate.candidateId()).orElse(null);
        if (publication == null || !"PENDING".equals(publication.status)
                || !matchesPublication(publication, candidate)) {
            return false;
        }
        Instant now = Instant.now();
        publication.receiptCheckedAt = now;
        JointContext joint = jointContext(publication.contentId);
        if (joint != null) {
            materials.invalidateJointMaterials(joint.request().id, joint.refs(),
                    failureCode == null ? "PUBLICATION_INVALIDATED" : failureCode, now);
        }
        // Keep the shared receipt-before-course lock order even when rejecting a verified scope.
        String cleanupScope = verifiedScopeFor(candidate);
        if ("PUBLICATION_STALE".equals(failureCode) || "CANDIDATE_SUPERSEDED".equals(failureCode)
                || "PUBLICATION_NOT_PENDING".equals(failureCode)) {
            markSuperseded(publication);
        } else {
            // A business conflict or an unacceptable verification result terminalises the candidate:
            // only resubmitting an edited draft can publish it, never another retry of this attempt.
            publication.status = "INVALIDATED";
            publication.failureCode = failureCode;
            publication.updatedAt = now;
            repo.course(publication.courseId, true).ifPresent(course -> {
                if (course.publicationEpoch == candidate.publicationEpoch()
                        && Objects.equals(course.currentPublishedContentId, publication.expectedPublishedContentId)) {
                    course.publicationStatus = "FAILED";
                    course.lastPublicationError = failureCode;
                    course.updatedAt = now;
                }
            });
        }
        if (cleanupScope != null) {
            indexOutbox.recordCleanup(new PublicationPort.RetiredScope(candidate, cleanupScope), now);
        }
        repo.flush();
        return true;
    }

    private boolean applyLatestLocked(PublicationPort.Candidate candidate) {
        Optional<PublicationPort.Receipt> receipt = publications.lockLatestReceipt(candidate);
        if (receipt.isEmpty()) {
            return false;
        }
        applyLockedReceipt(candidate, receipt.get());
        return true;
    }

    private void reconcileJointCandidate(PublicationPort.Candidate candidate) {
        CoursePublicationEntity publication = repo.publication(candidate.candidateId()).orElse(null);
        JointContext joint = jointContext(candidate.candidateId());
        if (publication == null || joint == null || !"PENDING".equals(publication.status)
                || !matchesPublication(publication, candidate)) {
            return;
        }
        reconcileJoint(candidate, publication, joint);
    }

    private boolean reconcileJoint(PublicationPort.Candidate candidate, CoursePublicationEntity publication,
            JointContext joint) {
        if (!"PENDING".equals(publication.status) || !matchesPublication(publication, candidate)) {
            return false;
        }
        Instant now = Instant.now();
        Optional<PublicationPort.Receipt> courseReceipt = publications.latestReceipt(candidate);
        if (courseReceipt.isEmpty()) {
            return false;
        }
        PublicationPort.Receipt receipt = courseReceipt.get();
        PublicationPort.ExecutionKey execution = validatedExecution(candidate, receipt.execution());
        if (receipt.outcome() != PublicationPort.Outcome.VERIFIED) {
            handleJointCourseOutcome(publication, candidate, execution, receipt, joint, now);
            return true;
        }
        List<MaterialPorts.JointMaterialState> states = materials.inspectJointMaterials(joint.request().id,
                joint.refs());
        String problem = jointReadinessProblem(states, joint.refs(), now);
        if (problem == null) {
            return activateJointGroup(candidate, publication, joint, now);
        }
        if ("WAIT".equals(problem)) {
            return false;
        }
        throw CourseFailure.conflict("PUBLICATION_INVALIDATED", "A joint publication candidate is invalid.",
                Map.of("failureCode", problem));
    }

    private void handleJointCourseOutcome(CoursePublicationEntity publication, PublicationPort.Candidate candidate,
            PublicationPort.ExecutionKey execution, PublicationPort.Receipt receipt, JointContext joint,
            Instant now) {
        switch (receipt.outcome()) {
            case RETRYABLE_FAILURE -> recordRetryableAttempt(execution);
            case RETRIES_EXHAUSTED -> applyExhaustedReceipt(execution, receipt.failureCode());
            case SUPERSEDED -> {
                materials.invalidateJointMaterials(joint.request().id, joint.refs(), "CANDIDATE_SUPERSEDED", now);
                applySupersededReceipt(execution);
            }
            default -> throw CourseFailure.conflict("CANDIDATE_SUPERSEDED", "Unexpected receipt outcome.");
        }
    }

    private String jointReadinessProblem(List<MaterialPorts.JointMaterialState> states,
            List<MaterialPorts.JointMaterialRef> refs, Instant now) {
        if (states == null || states.size() != refs.size()) {
            return "MATERIAL_CANDIDATE_MISMATCH";
        }
        for (MaterialPorts.JointMaterialState state : states) {
            String status = state.materialVersionStatus();
            if ("AVAILABLE".equals(status)) {
                continue;
            }
            if ("PUBLICATION_FAILED".equals(status)) {
                return "WAIT";
            }
            if (!"APPROVED_PENDING_PUBLICATION".equals(status)) {
                return "MATERIAL_CANDIDATE_STATE_CHANGED";
            }
            if (state.indexInputDigest() == null || state.indexInputDigest().isBlank()) {
                return "MATERIAL_SOURCE_CHANGED";
            }
            var materialCandidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL,
                    state.materialId(), state.materialVersionId(), state.sourceRevision() + 1,
                    state.indexInputDigest());
            Optional<PublicationPort.Receipt> materialReceipt = publications.latestReceipt(materialCandidate);
            if (materialReceipt.isEmpty() || materialReceipt.get().outcome() != PublicationPort.Outcome.VERIFIED) {
                return "WAIT";
            }
        }
        return null;
    }

    private boolean activateJointGroup(PublicationPort.Candidate candidate, CoursePublicationEntity publication,
            JointContext joint, Instant now) {
        CourseContentEntity content = repo.content(publication.contentId).orElseThrow(() ->
                CourseFailure.notFound("PUBLICATION_NOT_FOUND", "Publication candidate not found."));
        DirectoryLocks directories = lockDirectory(content);
        List<MaterialPorts.ActivationTarget> activationTargets = activationTargets(content.id);
        MaterialPorts.JointActivationCheck check = materials.lockJointMaterialsForActivation(joint.request().id,
                joint.refs(), activationTargets, now);
        if (check.outcome() == MaterialPorts.JointActivationOutcome.NOT_READY) {
            return false;
        }
        if (check.outcome() == MaterialPorts.JointActivationOutcome.INVALIDATED) {
            throw CourseFailure.conflict("PUBLICATION_INVALIDATED", "A joint publication candidate is invalid.",
                    Map.of("failureCode", check.failureCode() == null ? "MATERIAL_CANDIDATE_INVALIDATED"
                            : check.failureCode()));
        }
        Optional<PublicationPort.Receipt> lockedCourse = publications.lockLatestReceipt(candidate);
        if (lockedCourse.isEmpty() || lockedCourse.get().outcome() != PublicationPort.Outcome.VERIFIED
                || lockedCourse.get().verification() == null) {
            return false;
        }
        if (!lockedMaterialReceiptsVerified(check.materials())) {
            return false;
        }
        PublicationPort.ExecutionKey activeExecution = validatedExecution(candidate,
                lockedCourse.get().execution());
        CourseContentEntity checkedContent = requireCandidateContent(activeExecution);
        String indexScope = requireIndexScope(lockedCourse.get().verification());
        CourseEntity course = requireLockedCourse(publication.courseId);
        if (courseStale(course, publication, candidate, activeExecution)) {
            materials.invalidateJointMaterials(joint.request().id, joint.refs(), "PUBLICATION_STALE", now);
            markSuperseded(publication);
            indexOutbox.recordCleanup(new PublicationPort.RetiredScope(candidate, indexScope), now);
            return true;
        }
        String materialFailure = materials.activateJointMaterials(joint.request().id, joint.refs(), now);
        if (materialFailure != null) {
            throw CourseFailure.conflict("PUBLICATION_INVALIDATED", "A joint material candidate is invalid.",
                    Map.of("failureCode", materialFailure));
        }
        applyDirectory(checkedContent, directories);
        requireActivationEvidence(activationTargets);
        completeActivation(course, checkedContent, publication, activeExecution, indexScope);
        publications.visibilityChanged();
        return true;
    }

    private boolean lockedMaterialReceiptsVerified(List<MaterialPorts.JointMaterialState> states) {
        for (MaterialPorts.JointMaterialState state : states) {
            if ("AVAILABLE".equals(state.materialVersionStatus())) {
                continue;
            }
            if (state.indexInputDigest() == null) {
                return false;
            }
            var materialCandidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL,
                    state.materialId(), state.materialVersionId(), state.sourceRevision() + 1,
                    state.indexInputDigest());
            Optional<PublicationPort.Receipt> locked = publications.lockLatestReceipt(materialCandidate);
            if (locked.isEmpty() || locked.get().outcome() != PublicationPort.Outcome.VERIFIED) {
                return false;
            }
        }
        return true;
    }

    private static boolean courseStale(CourseEntity course, CoursePublicationEntity publication,
            PublicationPort.Candidate candidate, PublicationPort.ExecutionKey execution) {
        return course.publicationEpoch != candidate.publicationEpoch()
                || !Objects.equals(course.currentPublishedContentId, publication.expectedPublishedContentId)
                || !"PENDING".equals(publication.status) || publication.attempt != execution.attempt();
    }

    private JointContext jointContext(UUID contentId) {
        CourseReviewRequestEntity request = repo.requestByPublicationContent(contentId).orElse(null);
        if (request == null) {
            return null;
        }
        List<CourseReviewMaterialEntity> rows = repo.reviewMaterials(request.id);
        if (rows == null || rows.isEmpty()) {
            return null;
        }
        return new JointContext(request, CourseJointReviewSupport.refs(rows));
    }

    private record JointContext(CourseReviewRequestEntity request,
            List<MaterialPorts.JointMaterialRef> refs) { }

    private static boolean matchesPublication(CoursePublicationEntity publication,
            PublicationPort.Candidate candidate) {
        if (!publication.courseId.equals(candidate.subjectId())
                || publication.publicationEpoch != candidate.publicationEpoch()) {
            return false;
        }
        return publication.inputDigest.equals(candidate.inputDigest());
    }

    private PublicationPort.Candidate candidateFor(CoursePublicationEntity publication) {
        return new PublicationPort.Candidate(PublicationPort.Kind.COURSE, publication.courseId,
                publication.contentId, publication.publicationEpoch, publication.inputDigest);
    }

    private String verifiedScopeFor(PublicationPort.Candidate candidate) {
        Optional<PublicationPort.Receipt> receipt = publications.lockLatestReceipt(candidate);
        if (receipt.isEmpty()
                || receipt.get().outcome() != PublicationPort.Outcome.VERIFIED
                || receipt.get().execution() == null
                || !sameCandidate(candidate, receipt.get().execution().candidate())
                || receipt.get().verification() == null
                || receipt.get().verification().indexScope() == null
                || receipt.get().verification().indexScope().isBlank()) {
            return null;
        }
        return receipt.get().verification().indexScope();
    }

    private void applyLockedReceipt(PublicationPort.Candidate candidate, PublicationPort.Receipt receipt) {
        PublicationPort.ExecutionKey execution = validatedExecution(candidate, receipt.execution());
        switch (receipt.outcome()) {
            case VERIFIED -> applyVerifiedReceipt(execution, receipt.verification());
            case RETRYABLE_FAILURE -> recordRetryableAttempt(execution);
            case SUPERSEDED -> applySupersededReceipt(execution);
            case RETRIES_EXHAUSTED -> applyExhaustedReceipt(execution, receipt.failureCode());
        }
    }

    private static PublicationPort.ExecutionKey validatedExecution(PublicationPort.Candidate candidate,
            PublicationPort.ExecutionKey execution) {
        if (execution == null || !sameCandidate(candidate, execution.candidate())) {
            throw CourseFailure.conflict("CANDIDATE_SUPERSEDED", "The publication receipt candidate does not match.");
        }
        return execution;
    }

    private static boolean sameCandidate(PublicationPort.Candidate left, PublicationPort.Candidate right) {
        return right != null && left.kind() == right.kind() && left.subjectId().equals(right.subjectId())
                && left.candidateId().equals(right.candidateId())
                && left.publicationEpoch() == right.publicationEpoch()
                && Objects.equals(left.inputDigest(), right.inputDigest());
    }

    private void applyVerifiedReceipt(PublicationPort.ExecutionKey execution,
            PublicationPort.Verification verification) {
        if (jointContext(execution.candidate().candidateId()) != null) {
            return;
        }
        CoursePublicationEntity publication = repo.publication(execution.candidate().candidateId()).orElse(null);
        if (publication != null) {
            if ("VERIFIED".equals(publication.status)) {
                return;
            }
            if (execution.attempt() < publication.attempt) {
                return;
            }
        }
        CourseContentEntity content = requireCandidateContent(execution);
        activateLocked(content, execution, verification);
    }

    private void recordRetryableAttempt(PublicationPort.ExecutionKey execution) {
        CoursePublicationEntity publication = repo.publication(execution.candidate().candidateId()).orElse(null);
        if (publication == null || !"PENDING".equals(publication.status)
                || publication.publicationEpoch != execution.candidate().publicationEpoch()
                || execution.attempt() < publication.attempt) {
            return;
        }
        if (execution.attempt() > publication.attempt) {
            publication.attempt = execution.attempt();
            publication.updatedAt = Instant.now();
            repo.flush();
        }
    }

    private void applySupersededReceipt(PublicationPort.ExecutionKey execution) {
        CoursePublicationEntity publication = repo.publication(execution.candidate().candidateId()).orElse(null);
        if (publication == null || !"PENDING".equals(publication.status)
                || publication.publicationEpoch != execution.candidate().publicationEpoch()
                || execution.attempt() < publication.attempt) {
            return;
        }
        if (execution.attempt() > publication.attempt) {
            publication.attempt = execution.attempt();
            publication.updatedAt = Instant.now();
        }
        markSuperseded(publication);
    }

    private void applyExhaustedReceipt(PublicationPort.ExecutionKey execution, String failureCode) {
        PublicationPort.Candidate candidate = execution.candidate();
        CoursePublicationEntity publication = repo.publication(candidate.candidateId()).orElse(null);
        if (publication == null || !"PENDING".equals(publication.status)
                || publication.publicationEpoch != candidate.publicationEpoch()
                || execution.attempt() < publication.attempt) {
            return;
        }
        Instant now = Instant.now();
        publication.attempt = Math.max(publication.attempt, execution.attempt());
        publication.status = "FAILED";
        publication.failureCode = failureCode;
        publication.updatedAt = now;
        repo.course(publication.courseId, true).ifPresent(course -> {
            if (course.publicationEpoch == candidate.publicationEpoch()
                    && Objects.equals(course.currentPublishedContentId, publication.expectedPublishedContentId)) {
                course.publicationStatus = "FAILED";
                course.lastPublicationError = failureCode;
                course.updatedAt = now;
            }
        });
        repo.flush();
    }

    @Transactional
    public Activation activateVerified(PublicationPort.ExecutionKey execution) {
        CourseContentEntity content = requireCandidateContent(execution);
        PublicationPort.Receipt receipt = requireVerifiedReceipt(publications, execution);
        return activateLocked(content, execution, receipt.verification());
    }

    private Activation activateLocked(CourseContentEntity content, PublicationPort.ExecutionKey execution,
            PublicationPort.Verification verification) {
        String indexScope = requireIndexScope(verification);
        PublicationPort.Candidate candidate = execution.candidate();
        DirectoryLocks directories = lockDirectory(content);
        applyDirectory(content, directories);
        requireActivationEvidence(activationTargets(content.id));
        CourseEntity course = requireLockedCourse(content.courseId);
        CoursePublicationEntity publication = requireLockedPublication(content, course, candidate, execution);
        Activation activation = completeActivation(course, content, publication, execution, indexScope);
        publications.visibilityChanged();
        return activation;
    }

    private CourseContentEntity requireCandidateContent(PublicationPort.ExecutionKey execution) {
        PublicationPort.Candidate candidate = execution.candidate();
        if (candidate.kind() != PublicationPort.Kind.COURSE) {
            throw CourseFailure.badRequest("INVALID_PUBLICATION", "Only course candidates can be activated.");
        }
        CourseContentEntity content = repo.content(candidate.candidateId()).orElseThrow(() ->
                CourseFailure.notFound("PUBLICATION_NOT_FOUND", "Publication candidate not found."));
        if (!PUBLISHED.equals(content.kind)) {
            throw CourseFailure.conflict("CANDIDATE_SUPERSEDED", "The candidate is not a frozen course content.");
        }
        CoursePublicationEntity publication = repo.publication(candidate.candidateId()).orElseThrow(() ->
                CourseFailure.notFound("PUBLICATION_NOT_FOUND", "Publication candidate not found."));
        if ("SUPERSEDED".equals(publication.status)
                || publication.publicationEpoch != candidate.publicationEpoch()) {
            throw CourseFailure.conflict("CANDIDATE_SUPERSEDED", "The candidate is no longer current.");
        }
        if (!publication.inputDigest.equals(candidate.inputDigest())) {
            throw CourseFailure.conflict("CANDIDATE_SUPERSEDED", "The publication input digest changed.");
        }
        if (execution.attempt() < publication.attempt) {
            throw CourseFailure.conflict("CANDIDATE_SUPERSEDED", "The publication attempt is stale.");
        }
        if (execution.attempt() > publication.attempt) {
            publication.attempt = execution.attempt();
            publication.updatedAt = Instant.now();
        }
        if (!"PENDING".equals(publication.status)) {
            throw CourseFailure.conflict("PUBLICATION_NOT_PENDING", "The candidate is not pending publication.");
        }
        return content;
    }

    private static PublicationPort.Receipt requireVerifiedReceipt(PublicationPort port,
            PublicationPort.ExecutionKey execution) {
        PublicationPort.Receipt receipt = port.lockCurrentReceipt(execution).orElseThrow(() ->
                CourseFailure.conflict("CANDIDATE_SUPERSEDED", "The publication attempt is not current."));
        if (receipt.outcome() != PublicationPort.Outcome.VERIFIED) {
            throw CourseFailure.conflict("PUBLICATION_NOT_VERIFIED", "The publication is not verified.");
        }
        validatedExecution(execution.candidate(), receipt.execution());
        return receipt;
    }

    private static String requireIndexScope(PublicationPort.Verification verification) {
        if (verification == null || verification.indexScope() == null || verification.indexScope().isBlank()) {
            throw CourseFailure.conflict("PUBLICATION_NOT_VERIFIED",
                    "The verified publication receipt has no exact index scope.");
        }
        return verification.indexScope();
    }

    private void requireActivationEvidence(List<MaterialPorts.ActivationTarget> targets) {
        Optional<List<MaterialPorts.ActivationEvidence>> evidence =
                activations.lockAndValidate(targets);
        if (evidence.isEmpty()) {
            throw CourseFailure.conflict("BINDING_MATERIAL_NOT_AVAILABLE",
                    "A bound material is not eligible for publication.");
        }
    }

    private CourseEntity requireLockedCourse(UUID courseId) {
        return repo.course(courseId, true).orElseThrow(() ->
                CourseFailure.notFound("COURSE_NOT_FOUND", "Course not found."));
    }

    private CoursePublicationEntity requireLockedPublication(CourseContentEntity content, CourseEntity course,
            PublicationPort.Candidate candidate, PublicationPort.ExecutionKey execution) {
        CoursePublicationEntity publication = repo.publication(content.id).orElseThrow(() ->
                CourseFailure.notFound("PUBLICATION_NOT_FOUND", "Publication candidate not found."));
        if (course.publicationEpoch != candidate.publicationEpoch()
                || !Objects.equals(course.currentPublishedContentId, publication.expectedPublishedContentId)
                || !"PENDING".equals(publication.status) || publication.attempt != execution.attempt()) {
            markSuperseded(publication);
            throw CourseFailure.conflict("PUBLICATION_STALE", "The course changed after this candidate.");
        }
        return publication;
    }

    private Activation completeActivation(CourseEntity course, CourseContentEntity content,
            CoursePublicationEntity publication, PublicationPort.ExecutionKey execution, String indexScope) {
        Instant now = Instant.now();
        UUID retiredContentId = course.currentPublishedContentId;
        boolean first = course.firstPublishedAt == null;
        String event = first ? "FIRST_PUBLISH"
                : course.currentPublishedContentId == null ? "REPUBLISH" : "UPDATE_PUBLISH";
        CourseReviewRequestEntity request = repo.requestByPublicationContent(content.id).orElse(null);
        CourseSnapshotEntity snapshot = new CourseSnapshotEntity();
        snapshot.id = UUID.randomUUID();
        snapshot.courseId = course.id;
        snapshot.event = event;
        snapshot.contentId = content.id;
        snapshot.publishedFlag = true;
        snapshot.reviewRequestId = request == null ? null : request.id;
        snapshot.takenAt = now;
        snapshot.takenBy = request == null || request.reviewerId == null ? course.createdBy : request.reviewerId;
        repo.persist(snapshot);
        addSnapshotBindings(snapshot.id, content.id);
        if (retiredContentId != null && !retiredContentId.equals(content.id)) {
            repo.publication(retiredContentId).ifPresent(value -> indexOutbox.recordPublishedCleanup(value, now));
        }
        supersedePublications(course.id, content.id, now)
                .forEach(value -> indexOutbox.recordPublishedCleanup(value, now));
        course.currentPublishedContentId = content.id;
        course.publicationEpoch++;
        if (first) {
            course.firstPublishedAt = now;
        }
        course.publicationStatus = "PUBLISHED";
        course.lastPublicationError = null;
        course.updatedAt = now;
        publication.status = "VERIFIED";
        publication.indexScope = indexScope;
        publication.updatedAt = now;
        if (request != null) {
            request.snapshotId = snapshot.id;
        }
        repo.flush();
        return new Activation(course.id, content.id, snapshot.id, event, course.publicationEpoch);
    }

    public record Activation(UUID courseId, UUID contentId, UUID snapshotId, String event, long publicationEpoch) { }

    private void markSuperseded(CoursePublicationEntity publication) {
        if (!"SUPERSEDED".equals(publication.status)) {
            publication.status = "SUPERSEDED";
            publication.updatedAt = Instant.now();
            repo.flush();
        }
    }

    private List<MaterialPorts.ActivationTarget> activationTargets(UUID contentId) {
        List<MaterialPorts.ActivationTarget> targets = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Map<UUID, Set<UUID>> referencedMaterials = new HashMap<>();
        for (CourseSectionReferenceEntity reference : repo.references(contentId)) {
            MaterialPorts.ActivationTarget target = new MaterialPorts.ActivationTarget(reference.materialId,
                    reference.logicalFileId, CoursePorts.DisplayMode.valueOf(reference.displayMode));
            if (seen.add(target.toString())) {
                targets.add(target);
            }
            referencedMaterials.computeIfAbsent(reference.sectionId, key -> new HashSet<>())
                    .add(reference.materialId);
        }
        for (CourseBindingEntity binding : repo.bindings(contentId)) {
            boolean covered = "SECTION".equals(binding.targetType)
                    && referencedMaterials.getOrDefault(binding.targetId, Set.of()).contains(binding.materialId);
            if (!covered) {
                MaterialPorts.ActivationTarget target = new MaterialPorts.ActivationTarget(binding.materialId,
                        null, null);
                if (seen.add(target.toString())) {
                    targets.add(target);
                }
            }
        }
        return targets;
    }

    private void addSnapshotBindings(UUID snapshotId, UUID contentId) {
        for (CourseBindingEntity binding : repo.bindings(contentId)) {
            CourseSnapshotBindingEntity row = new CourseSnapshotBindingEntity();
            row.id = UUID.randomUUID();
            row.snapshotId = snapshotId;
            row.targetType = binding.targetType;
            row.targetId = binding.targetId;
            row.materialId = binding.materialId;
            row.materialNameSnapshot = materialNames(List.of(binding.materialId))
                    .getOrDefault(binding.materialId, binding.materialId.toString());
            row.materialVersionLabelSnapshot = null;
            repo.persist(row);
        }
    }

    /** Locks directory rows by ID before any material, version or course lock is taken. */
    private DirectoryLocks lockDirectory(CourseContentEntity content) {
        List<CourseCategoryRenameProposalEntity> categoryRenames = repo.categoryRenames(content.id);
        List<CourseTagRenameProposalEntity> tagRenames = repo.tagRenames(content.id);
        Set<UUID> categoryIds = categoryIds(content, categoryRenames);
        Set<UUID> tagIds = tagIds(content, tagRenames);
        List<CourseCategoryEntity> categories = lockCategories(categoryIds);
        List<CourseTagEntity> tags = lockTags(tagIds);
        return new DirectoryLocks(categoryRenames, tagRenames, categoryIds, categories, tags);
    }

    private void applyDirectory(CourseContentEntity content, DirectoryLocks directories) {
        activateCategories(content.courseId, directories.categories(), directories.categoryIds());
        activateTags(content.courseId, directories.tags());
        applyCategoryRenames(directories.categoryRenames(), directories.categories());
        applyTagRenames(directories.tagRenames(), directories.tags());
    }

    private record DirectoryLocks(List<CourseCategoryRenameProposalEntity> categoryRenames,
            List<CourseTagRenameProposalEntity> tagRenames, Set<UUID> categoryIds,
            List<CourseCategoryEntity> categories, List<CourseTagEntity> tags) { }

    private static Set<UUID> categoryIds(CourseContentEntity content,
            List<CourseCategoryRenameProposalEntity> renames) {
        Set<UUID> ids = new TreeSet<>();
        if (content.categoryId != null) {
            ids.add(content.categoryId);
        }
        for (CourseCategoryRenameProposalEntity rename : renames) {
            ids.add(rename.directoryId);
        }
        return ids;
    }

    private Set<UUID> tagIds(CourseContentEntity content, List<CourseTagRenameProposalEntity> renames) {
        Set<UUID> ids = new TreeSet<>();
        for (CourseContentTagEntity tag : repo.contentTags(content.id)) {
            ids.add(tag.tagId);
        }
        for (CourseTagRenameProposalEntity rename : renames) {
            ids.add(rename.directoryId);
        }
        return ids;
    }

    private List<CourseCategoryEntity> lockCategories(Set<UUID> categoryIds) {
        List<CourseCategoryEntity> categories = new ArrayList<>();
        for (UUID categoryId : categoryIds) {
            categories.add(repo.category(categoryId, true).orElseThrow(() ->
                    CourseFailure.conflict("DIRECTORY_NOT_FOUND", "Category not found.")));
        }
        return categories;
    }

    private List<CourseTagEntity> lockTags(Set<UUID> tagIds) {
        List<CourseTagEntity> tags = new ArrayList<>();
        for (UUID tagId : tagIds) {
            tags.add(repo.tag(tagId, true).orElseThrow(() ->
                    CourseFailure.conflict("DIRECTORY_NOT_FOUND", "Tag not found.")));
        }
        return tags;
    }

    private void activateCategories(UUID courseId, List<CourseCategoryEntity> categories,
            Set<UUID> categoryIds) {
        for (CourseCategoryEntity category : categories) {
            if (categoryIds.contains(category.id) && category.status != null) {
                activateCategory(courseId, category);
            }
        }
    }

    private void activateTags(UUID courseId, List<CourseTagEntity> tags) {
        for (CourseTagEntity tag : tags) {
            activateTag(courseId, tag);
        }
    }

    private void applyCategoryRenames(List<CourseCategoryRenameProposalEntity> renames,
            List<CourseCategoryEntity> categories) {
        for (CourseCategoryRenameProposalEntity rename : renames) {
            CourseCategoryEntity category = categories.stream()
                    .filter(value -> value.id.equals(rename.directoryId)).findFirst().orElseThrow();
            if (category.directoryRevision != rename.expectedDirectoryRevision) {
                throw CourseFailure.conflict("DIRECTORY_REVISION_CONFLICT", "The category changed.");
            }
            if (repo.directoryNameExists("category", rename.proposedNormalizedName, category.id)) {
                throw CourseFailure.conflict("DIRECTORY_NAME_EXISTS", "The category name already exists.");
            }
            category.name = rename.proposedName;
            category.normalizedName = rename.proposedNormalizedName;
            category.status = "ACTIVE";
            category.directoryRevision++;
            category.updatedAt = Instant.now();
        }
    }

    private void applyTagRenames(List<CourseTagRenameProposalEntity> renames, List<CourseTagEntity> tags) {
        for (CourseTagRenameProposalEntity rename : renames) {
            CourseTagEntity tag = tags.stream().filter(value -> value.id.equals(rename.directoryId))
                    .findFirst().orElseThrow();
            if (tag.directoryRevision != rename.expectedDirectoryRevision) {
                throw CourseFailure.conflict("DIRECTORY_REVISION_CONFLICT", "The tag changed.");
            }
            if (repo.directoryNameExists("tag", rename.proposedNormalizedName, tag.id)) {
                throw CourseFailure.conflict("DIRECTORY_NAME_EXISTS", "The tag name already exists.");
            }
            tag.name = rename.proposedName;
            tag.normalizedName = rename.proposedNormalizedName;
            tag.status = "ACTIVE";
            tag.directoryRevision++;
            tag.updatedAt = Instant.now();
        }
    }

    private void activateCategory(UUID courseId, CourseCategoryEntity category) {
        if ("DISABLED".equals(category.status)) {
            throw CourseFailure.conflict("DIRECTORY_UNAVAILABLE", "The category is disabled.");
        }
        if ("PROPOSED".equals(category.status)) {
            if (!courseId.equals(category.proposedForCourseId)) {
                throw CourseFailure.conflict("DIRECTORY_NOT_FOUND", "The category proposal belongs elsewhere.");
            }
            if (repo.directoryNameExists("category", category.normalizedName, category.id)) {
                throw CourseFailure.conflict("DIRECTORY_NAME_EXISTS", "The category name already exists.");
            }
            category.status = "ACTIVE";
            category.directoryRevision++;
            category.updatedAt = Instant.now();
        }
    }

    private void activateTag(UUID courseId, CourseTagEntity tag) {
        if ("DISABLED".equals(tag.status)) {
            throw CourseFailure.conflict("DIRECTORY_UNAVAILABLE", "The tag is disabled.");
        }
        if ("PROPOSED".equals(tag.status)) {
            if (!courseId.equals(tag.proposedForCourseId)) {
                throw CourseFailure.conflict("DIRECTORY_NOT_FOUND", "The tag proposal belongs elsewhere.");
            }
            if (repo.directoryNameExists("tag", tag.normalizedName, tag.id)) {
                throw CourseFailure.conflict("DIRECTORY_NAME_EXISTS", "The tag name already exists.");
            }
            tag.status = "ACTIVE";
            tag.directoryRevision++;
            tag.updatedAt = Instant.now();
        }
    }
}
