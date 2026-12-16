package io.github.iy88.project2.material;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.material.audit.MaterialChangeLogRepository;
import io.github.iy88.project2.material.kernel.MaterialAccounts;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialTakedownStatus;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.kernel.MaterialViews;
import io.github.iy88.project2.material.takedown.MaterialTakedownEntity;
import io.github.iy88.project2.material.takedown.MaterialTakedownRepository;
import io.github.iy88.project2.material.takedown.MaterialTakedowns;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialObjectEntity;
import io.github.iy88.project2.material.upload.MaterialObjectRepository;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/** Takedown impact, confirmation, decision and cleanup branches. */
class MaterialTakedownBranchesTest {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID ADMIN = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static final UUID REQUEST = UUID.fromString("00000000-0000-4000-8000-000000000005");
    private static final UUID COURSE = UUID.fromString("00000000-0000-4000-8000-000000000006");
    private static final UUID SECTION = UUID.fromString("00000000-0000-4000-8000-000000000007");
    private static final UUID CONTENT = UUID.fromString("00000000-0000-4000-8000-000000000008");
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");

    private final MaterialRepository materials = mock(MaterialRepository.class);
    private final MaterialVersionRepository versions = mock(MaterialVersionRepository.class);
    private final MaterialTakedownRepository takedowns = mock(MaterialTakedownRepository.class);
    private final MaterialChangeLogRepository changes = mock(MaterialChangeLogRepository.class);
    private final MaterialAccounts accounts = mock(MaterialAccounts.class);
    private final MaterialFileRepository files = mock(MaterialFileRepository.class);
    private final MaterialObjectRepository objects = mock(MaterialObjectRepository.class);
    private final MaterialTasks tasks = mock(MaterialTasks.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<CoursePorts> courses = mock(ObjectProvider.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<PublicationPort> publications = mock(ObjectProvider.class);
    private final PublicationPort publicationPort = mock(PublicationPort.class);
    private final CoursePorts ports = mock(CoursePorts.class);
    private MaterialTakedowns service;

    @BeforeEach
    void setup() {
        service = new MaterialTakedowns(materials, versions, takedowns, changes, accounts, files, objects, tasks,
                courses, publications);
        when(courses.getIfAvailable()).thenReturn(ports);
        when(publications.getIfAvailable()).thenReturn(publicationPort);
        when(publicationPort.lockLatestReceipt(any())).thenReturn(Optional.empty());
        when(accounts.summary(any())).thenReturn(new MaterialViews.AccountSummary(ACTOR, "Teacher"));
        when(ports.activeProjection(any(), any())).thenReturn(new CoursePorts.ActiveProjection(List.of(), List.of(),
                List.of(), List.of()));
        when(ports.takedownImpact(any(), any())).thenReturn(new CoursePorts.TakedownImpact(List.of(), "fp"));
        when(materials.require(MATERIAL, true)).thenReturn(material());
        when(materials.require(MATERIAL, false)).thenReturn(material());
        MaterialVersionEntity available = version(MaterialVersionStatus.AVAILABLE);
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(available));
        when(versions.available(MATERIAL, true)).thenReturn(Optional.of(available));
        when(versions.require(VERSION, false)).thenReturn(available);
        when(versions.require(VERSION, true)).thenReturn(available);
        when(files.active(any(), anyBoolean())).thenReturn(Optional.empty());
        when(versions.candidate(any(), anyBoolean())).thenReturn(Optional.empty());
    }

    @Test
    void requestValidatesReasonAuthorityAndAvailability() {
        assertEquals("INVALID_REQUEST", failure(() -> service.request(ACTOR, false, MATERIAL, " ", NOW)).code());
        assertEquals("MATERIAL_NOT_MAINTAINED",
                failure(() -> service.request(ADMIN, false, MATERIAL, "reason", NOW)).code());
        when(versions.available(MATERIAL, false)).thenReturn(Optional.empty());
        assertEquals("MATERIAL_NOT_AVAILABLE",
                failure(() -> service.request(ADMIN, true, MATERIAL, "reason", NOW)).code());
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(version(MaterialVersionStatus.AVAILABLE)));
        when(takedowns.open(MATERIAL)).thenReturn(Optional.of(request(MaterialTakedownStatus.OPEN)));
        assertEquals("TAKEDOWN_REQUEST_EXISTS",
                failure(() -> service.request(ADMIN, true, MATERIAL, "reason", NOW)).code());
    }

    @Test
    void requestBuildsImpactGroupedBySectionAndCourse() {
        CoursePorts.ActiveCourseIdentity active = new CoursePorts.ActiveCourseIdentity(COURSE, CONTENT, 1);
        when(ports.takedownImpact(MATERIAL, VERSION))
                .thenReturn(new CoursePorts.TakedownImpact(List.of(active), "fp"));
        when(ports.activeProjection(any(), any())).thenReturn(new CoursePorts.ActiveProjection(List.of(),
                List.of(new CoursePorts.Binding(UUID.randomUUID(),
                        new CoursePorts.SectionContext(COURSE, CONTENT, SECTION), MATERIAL),
                        new CoursePorts.Binding(UUID.randomUUID(),
                                new CoursePorts.SectionContext(COURSE, CONTENT, UUID.randomUUID()),
                                UUID.randomUUID())),
                List.of(), List.of()));
        MaterialViews.TakedownAccepted accepted = service.request(ACTOR, false, MATERIAL, "reason", NOW);
        assertEquals("fp", accepted.impact().fingerprint());
        assertEquals(List.of(SECTION), accepted.impact().publishedCourses().getFirst().bindings().stream()
                .filter(binding -> "SECTION".equals(binding.targetType().name())).map(
                        MaterialViews.TakedownBinding::targetId).toList());
        verify(takedowns).persist(any(MaterialTakedownEntity.class));
    }

    @Test
    void impactValidatesOwnershipAndMissingCoursePort() {
        MaterialTakedownEntity foreign = new MaterialTakedownEntity(REQUEST, UUID.randomUUID(), VERSION, ACTOR,
                "reason", NOW);
        when(takedowns.require(REQUEST, false)).thenReturn(foreign);
        assertEquals("TAKEDOWN_REQUEST_NOT_FOUND",
                failure(() -> service.impact(ACTOR, false, MATERIAL, REQUEST)).code());
        when(takedowns.require(REQUEST, false)).thenReturn(request(MaterialTakedownStatus.OPEN));
        when(courses.getIfAvailable()).thenReturn(null);
        assertEquals("DEPENDENCY_UNAVAILABLE",
                failure(() -> service.impact(ACTOR, false, MATERIAL, REQUEST)).code());
    }

    @Test
    void confirmRejectsClosedAndUnconfirmedChangedTargets() {
        when(takedowns.require(REQUEST, false)).thenReturn(request(MaterialTakedownStatus.WITHDRAWN));
        when(takedowns.require(REQUEST, true)).thenReturn(request(MaterialTakedownStatus.WITHDRAWN));
        assertEquals("TAKEDOWN_REQUEST_CLOSED",
                failure(() -> service.confirm(ACTOR, false, REQUEST, "fp", NOW)).code());

        MaterialTakedownEntity open = request(MaterialTakedownStatus.OPEN);
        when(takedowns.require(REQUEST, false)).thenReturn(open);
        when(takedowns.require(REQUEST, true)).thenReturn(open);
        when(versions.available(MATERIAL, false)).thenReturn(Optional.empty());
        MaterialViews.Takedown confirmed = service.confirm(ACTOR, false, REQUEST, "fp", NOW);
        assertEquals(VERSION, confirmed.impactConfirmedVersionId());

        MaterialTakedownEntity changed = request(MaterialTakedownStatus.OPEN);
        when(takedowns.require(REQUEST, false)).thenReturn(changed);
        when(takedowns.require(REQUEST, true)).thenReturn(changed);
        UUID next = UUID.randomUUID();
        MaterialVersionEntity nextVersion = new MaterialVersionEntity(next, MATERIAL, 2, "v2", ACTOR, NOW);
        nextVersion.submit("fp2", NOW);
        nextVersion.approve();
        nextVersion.activate(NOW);
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(nextVersion));
        assertEquals("TAKEDOWN_TARGET_CHANGED",
                failure(() -> service.confirm(ACTOR, false, REQUEST, "fp", NOW)).code());
        verify(changes).persist(any());
    }

    @Test
    void decideRejectsClosedAndUnknownDecisionsAndReleasesRestrictionOnRejection() {
        MaterialTakedownEntity closed = request(MaterialTakedownStatus.APPROVED);
        when(takedowns.require(REQUEST, false)).thenReturn(closed);
        when(takedowns.require(REQUEST, true)).thenReturn(closed);
        assertEquals("TAKEDOWN_REQUEST_CLOSED",
                failure(() -> service.decide(ADMIN, "ADMIN", REQUEST, "REJECT", "r", "fp", NOW)).code());

        MaterialEntity restricted = material();
        restricted.restrict(true);
        when(materials.require(MATERIAL, true)).thenReturn(restricted);
        MaterialTakedownEntity open = request(MaterialTakedownStatus.OPEN);
        when(takedowns.require(REQUEST, false)).thenReturn(open);
        when(takedowns.require(REQUEST, true)).thenReturn(open);
        assertEquals("INVALID_REQUEST",
                failure(() -> service.decide(ADMIN, "ADMIN", REQUEST, "MAYBE", "r", "fp", NOW)).code());
        MaterialViews.TakedownDecided rejected = service.decide(ADMIN, "ADMIN", REQUEST, "REJECT", "reason", "fp",
                NOW);
        assertEquals("REJECTED", rejected.status().name());
        assertTrue(!restricted.restrictNewBinding());
        verify(changes).persist(any());
    }

    @Test
    void approvalRequiresConfirmationAndMatchingSnapshots() {
        MaterialTakedownEntity open = request(MaterialTakedownStatus.OPEN);
        stubRequest(open);
        assertEquals("IMPACT_NOT_CONFIRMED",
                failure(() -> service.decide(ADMIN, "ADMIN", REQUEST, "APPROVE", "r", "fp", NOW)).code());

        MaterialTakedownEntity confirmed = confirmedRequest();
        stubRequest(confirmed);
        assertEquals("IMPACT_CHANGED",
                failure(() -> service.decide(ADMIN, "ADMIN", REQUEST, "APPROVE", "r", "other", NOW)).code());
        when(ports.recheckAndApplyTakedown(any(), any(), any())).thenReturn(null);
        when(courses.getIfAvailable()).thenReturn(null);
        assertEquals("DEPENDENCY_UNAVAILABLE",
                failure(() -> service.decide(ADMIN, "ADMIN", REQUEST, "APPROVE", "r", "fp", NOW)).code());
    }

    @Test
    void approvalTakesVersionOffShelfCleansObjectsWithdrawsCandidateAndRecordsCourses() {
        MaterialEntity material = material();
        when(materials.require(MATERIAL, true)).thenReturn(material);
        MaterialTakedownEntity confirmed = confirmedRequest();
        stubRequest(confirmed);
        MaterialFileEntity file = new MaterialFileEntity(UUID.randomUUID(), VERSION, UUID.randomUUID(), "a.pdf",
                "application/pdf", 10, NOW);
        UUID objectId = UUID.randomUUID();
        file.confirm(objectId, 10, "abc");
        MaterialObjectEntity object = new MaterialObjectEntity(objectId, "key", "application/pdf", NOW);
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(objects.find(objectId, true)).thenReturn(Optional.of(object));
        MaterialVersionEntity candidate = new MaterialVersionEntity(UUID.randomUUID(), MATERIAL, 2, "v2", ACTOR, NOW);
        candidate.submit("fp2", NOW);
        candidate.approve();
        when(versions.candidate(MATERIAL, true)).thenReturn(Optional.of(candidate));
        when(files.active(eq(candidate.id()), anyBoolean())).thenReturn(Optional.empty());
        var candidateKey = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, MATERIAL, candidate.id(),
                1, "fp2");
        var execution = new PublicationPort.ExecutionKey(candidateKey, 1);
        when(publicationPort.lockLatestReceipt(candidateKey)).thenReturn(Optional.of(new PublicationPort.Receipt(
                execution, PublicationPort.Outcome.VERIFIED,
                new PublicationPort.Verification("gen", 1024, "candidate-scope", 1, 1, "digest"), null)));
        CoursePorts.ActiveCourseIdentity identity = new CoursePorts.ActiveCourseIdentity(COURSE, CONTENT, 1);
        when(ports.recheckAndApplyTakedown(any(), any(), any()))
                .thenReturn(new CoursePorts.TakedownImpact(List.of(identity), "fp"));
        MaterialViews.TakedownDecided decided = service.decide(ADMIN, "ADMIN", REQUEST, "APPROVE", "reason", "fp",
                NOW);
        assertEquals("APPROVED", decided.status().name());
        assertEquals(List.of(COURSE), decided.affectedCourses().stream()
                .map(MaterialViews.AffectedCourse::courseId).toList());
        assertEquals(MaterialVersionStatus.OFF_SHELF, versions.require(VERSION, false).status());
        assertEquals("CLEANUP_PENDING", object.objectStatus());
        verify(tasks).cleanup(objectId, "key", NOW);
        verify(tasks).indexCleanup(new PublicationPort.RetiredScope(candidateKey, "candidate-scope"), NOW);
        verify(publicationPort).visibilityChanged();
        assertEquals(MaterialTakedownStatus.APPROVED, confirmed.status());
        assertEquals(MaterialVersionStatus.WITHDRAWN, candidate.status());
    }

    @Test
    void withdrawIsIdempotentForWithdrawnRequestsAndRejectsClosedOnes() {
        MaterialTakedownEntity withdrawn = request(MaterialTakedownStatus.WITHDRAWN);
        stubRequest(withdrawn);
        assertEquals("WITHDRAWN", service.withdraw(ACTOR, false, REQUEST, NOW).status().name());
        MaterialTakedownEntity rejected = request(MaterialTakedownStatus.REJECTED);
        stubRequest(rejected);
        assertEquals("TAKEDOWN_REQUEST_CLOSED",
                failure(() -> service.withdraw(ACTOR, false, REQUEST, NOW)).code());
        MaterialTakedownEntity open = request(MaterialTakedownStatus.OPEN);
        stubRequest(open);
        MaterialEntity restricted = material();
        restricted.restrict(true);
        when(materials.require(MATERIAL, true)).thenReturn(restricted);
        assertEquals("FORBIDDEN",
                failure(() -> service.withdraw(ADMIN, false, REQUEST, NOW)).code());
        assertEquals("WITHDRAWN", service.withdraw(ADMIN, true, REQUEST, NOW).status().name());
        assertTrue(!restricted.restrictNewBinding());
    }

    private void stubRequest(MaterialTakedownEntity request) {
        when(takedowns.require(REQUEST, false)).thenReturn(request);
        when(takedowns.require(REQUEST, true)).thenReturn(request);
    }

    private static MaterialFailure failure(org.junit.jupiter.api.function.Executable executable) {
        return assertThrows(MaterialFailure.class, executable);
    }

    private static MaterialEntity material() {
        return new MaterialEntity(MATERIAL, "Notes", ACTOR, NOW);
    }

    private static MaterialTakedownEntity request(MaterialTakedownStatus status) {
        MaterialTakedownEntity request = new MaterialTakedownEntity(REQUEST, MATERIAL, VERSION, ACTOR, "reason", NOW);
        if (status == MaterialTakedownStatus.WITHDRAWN) {
            request.withdraw(NOW);
        } else if (status == MaterialTakedownStatus.REJECTED) {
            request.reject(ADMIN, "ADMIN", "no", NOW);
        } else if (status == MaterialTakedownStatus.APPROVED) {
            request.approve(ADMIN, "ADMIN", "yes", VERSION, null, NOW);
        }
        return request;
    }

    private static MaterialTakedownEntity confirmedRequest() {
        MaterialTakedownEntity request = request(MaterialTakedownStatus.OPEN);
        request.confirm("fp", "{}", NOW);
        return request;
    }

    private static MaterialVersionEntity version(MaterialVersionStatus status) {
        MaterialVersionEntity version = new MaterialVersionEntity(VERSION, MATERIAL, 1, "v1", ACTOR, NOW);
        version.submit("fp", NOW);
        version.approve();
        if (status == MaterialVersionStatus.AVAILABLE) {
            version.activate(NOW);
        }
        return version;
    }
}
