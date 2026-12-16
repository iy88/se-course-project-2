package io.github.iy88.project2.material;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.material.audit.MaterialChangeLogRepository;
import io.github.iy88.project2.material.kernel.MaterialAccounts;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialTakedownStatus;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.takedown.MaterialTakedownEntity;
import io.github.iy88.project2.material.takedown.MaterialTakedownRepository;
import io.github.iy88.project2.material.takedown.MaterialTakedowns;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/** Takedown request, impact confirmation and decision rules. */
class MaterialTakedownsTest {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID ADMIN = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static final UUID OTHER_VERSION = UUID.fromString("00000000-0000-4000-8000-000000000005");
    private static final UUID REQUEST = UUID.fromString("00000000-0000-4000-8000-000000000006");
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");

    private final MaterialRepository materials = mock(MaterialRepository.class);
    private final MaterialVersionRepository versions = mock(MaterialVersionRepository.class);
    private final MaterialTakedownRepository takedowns = mock(MaterialTakedownRepository.class);
    private final MaterialChangeLogRepository changes = mock(MaterialChangeLogRepository.class);
    private final MaterialAccounts accounts = mock(MaterialAccounts.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<CoursePorts> courses = mock(ObjectProvider.class);
    private final CoursePorts ports = mock(CoursePorts.class);
    private final MaterialTasks tasks = mock(MaterialTasks.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<PublicationPort> publications = mock(ObjectProvider.class);
    private final PublicationPort publicationPort = mock(PublicationPort.class);
    private MaterialTakedowns service;

    @BeforeEach
    void setup() {
        service = new MaterialTakedowns(materials, versions, takedowns, changes, accounts,
                mock(io.github.iy88.project2.material.version.MaterialFileRepository.class),
                mock(io.github.iy88.project2.material.upload.MaterialObjectRepository.class),
                tasks, courses, publications);
        when(courses.getIfAvailable()).thenReturn(ports);
        when(publications.getIfAvailable()).thenReturn(publicationPort);
        when(publicationPort.lockLatestReceipt(any())).thenReturn(Optional.empty());
        when(accounts.summary(any())).thenReturn(null);
        when(ports.activeProjection(any(), any())).thenReturn(new CoursePorts.ActiveProjection(List.of(), List.of(),
                List.of(), List.of()));
    }

    @Test
    void aSecondOpenRequestForTheSameMaterialIsRejected() {
        when(materials.require(MATERIAL, true)).thenReturn(material());
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(version()));
        when(takedowns.open(MATERIAL)).thenReturn(Optional.of(request(MaterialTakedownStatus.OPEN)));

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> service.request(ACTOR, false, MATERIAL, "reason", NOW));
        assertEquals("TAKEDOWN_REQUEST_EXISTS", failure.code());
    }

    @Test
    void confirmingAfterTheAvailableVersionChangedRebindsAndAsksForConfirmation() {
        MaterialTakedownEntity request = request(MaterialTakedownStatus.OPEN);
        when(takedowns.require(REQUEST, false)).thenReturn(request);
        when(takedowns.require(REQUEST, true)).thenReturn(request);
        when(materials.require(MATERIAL, true)).thenReturn(material());
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(
                version(OTHER_VERSION, MaterialVersionStatus.AVAILABLE)));

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> service.confirm(ACTOR, false, REQUEST, "fp", NOW));
        assertEquals("TAKEDOWN_TARGET_CHANGED", failure.code());
        assertEquals(OTHER_VERSION, request.targetVersionId());
        verify(changes).persist(any());
    }

    @Test
    void confirmingWithAChangedImpactIsRejected() {
        MaterialTakedownEntity request = request(MaterialTakedownStatus.OPEN);
        when(takedowns.require(REQUEST, false)).thenReturn(request);
        when(takedowns.require(REQUEST, true)).thenReturn(request);
        when(materials.require(MATERIAL, true)).thenReturn(material());
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(version()));
        when(versions.require(VERSION, false)).thenReturn(version());
        when(ports.takedownImpact(MATERIAL, VERSION)).thenReturn(
                new CoursePorts.TakedownImpact(List.of(), "fp-new"));

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> service.confirm(ACTOR, false, REQUEST, "fp-old", NOW));
        assertEquals("IMPACT_CHANGED", failure.code());
        verify(takedowns, never()).persist(any());
    }

    @Test
    void approvalRequiresAConfirmedImpactSnapshot() {
        MaterialTakedownEntity request = request(MaterialTakedownStatus.OPEN);
        when(takedowns.require(REQUEST, false)).thenReturn(request);
        when(takedowns.require(REQUEST, true)).thenReturn(request);
        when(materials.require(MATERIAL, true)).thenReturn(material());

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> service.decide(ADMIN, "ADMIN", REQUEST, "APPROVE", null, "fp", NOW));
        assertEquals("IMPACT_NOT_CONFIRMED", failure.code());
    }

    @Test
    void approvalTakesTheVersionOffShelfAndClosesTheRequest() {
        MaterialTakedownEntity request = request(MaterialTakedownStatus.OPEN);
        request.confirm("fp", "{\"fingerprint\":\"fp\"}", NOW);
        MaterialVersionEntity target = version();
        when(takedowns.require(REQUEST, false)).thenReturn(request);
        when(takedowns.require(REQUEST, true)).thenReturn(request);
        when(materials.require(MATERIAL, true)).thenReturn(material());
        when(versions.require(VERSION, true)).thenReturn(target);
        when(versions.available(MATERIAL, true)).thenReturn(Optional.of(target));
        when(versions.candidate(MATERIAL, true)).thenReturn(Optional.empty());
        when(ports.recheckAndApplyTakedown(MATERIAL, VERSION, "fp")).thenReturn(
                new CoursePorts.TakedownImpact(List.of(), "fp"));

        var decided = service.decide(ADMIN, "ADMIN", REQUEST, "APPROVE", null, "fp", NOW);

        assertEquals(MaterialTakedownStatus.APPROVED, decided.status());
        assertEquals(MaterialVersionStatus.OFF_SHELF, target.status());
    }

    @Test
    void approvalRetiresThePublishedScopeAndAdvancesVisibilityInTheCallersTransaction() {
        MaterialTakedownEntity request = request(MaterialTakedownStatus.OPEN);
        request.confirm("fp", "{\"fingerprint\":\"fp\"}", NOW);
        MaterialVersionEntity target = version();
        MaterialEntity material = material();
        material.advanceSourceRevision();
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, MATERIAL, VERSION, 1,
                "fingerprint");
        var execution = new PublicationPort.ExecutionKey(candidate, 1);
        when(publicationPort.lockLatestReceipt(candidate)).thenReturn(Optional.of(new PublicationPort.Receipt(
                execution, PublicationPort.Outcome.VERIFIED,
                new PublicationPort.Verification("gen", 1024, "scope-old", 1, 1, "digest"), null)));
        when(takedowns.require(REQUEST, false)).thenReturn(request);
        when(takedowns.require(REQUEST, true)).thenReturn(request);
        when(materials.require(MATERIAL, true)).thenReturn(material);
        when(versions.require(VERSION, true)).thenReturn(target);
        when(versions.available(MATERIAL, true)).thenReturn(Optional.of(target));
        when(versions.candidate(MATERIAL, true)).thenReturn(Optional.empty());
        when(ports.recheckAndApplyTakedown(MATERIAL, VERSION, "fp")).thenReturn(
                new CoursePorts.TakedownImpact(List.of(), "fp"));

        service.decide(ADMIN, "ADMIN", REQUEST, "APPROVE", null, "fp", NOW);

        verify(publicationPort).lockLatestReceipt(candidate);
        verify(publicationPort).visibilityChanged();
        verify(tasks).indexCleanup(new PublicationPort.RetiredScope(candidate, "scope-old"), NOW);
    }

    @Test
    void withdrawingReleasesTheBindingRestriction() {
        MaterialTakedownEntity request = request(MaterialTakedownStatus.OPEN);
        MaterialEntity material = material();
        material.restrict(true);
        when(takedowns.require(REQUEST, false)).thenReturn(request);
        when(takedowns.require(REQUEST, true)).thenReturn(request);
        when(materials.require(MATERIAL, true)).thenReturn(material);

        var withdrawn = service.withdraw(ACTOR, false, REQUEST, NOW);

        assertEquals(MaterialTakedownStatus.WITHDRAWN, withdrawn.status());
        assertEquals(false, material.restrictNewBinding());
        verify(changes).persist(any());
    }

    private static MaterialEntity material() {
        return new MaterialEntity(MATERIAL, "Notes", ACTOR, NOW);
    }

    private static MaterialTakedownEntity request(MaterialTakedownStatus status) {
        var request = new MaterialTakedownEntity(REQUEST, MATERIAL, VERSION, ACTOR, "reason", NOW);
        if (status == MaterialTakedownStatus.WITHDRAWN) {
            request.withdraw(NOW);
        }
        return request;
    }

    private static MaterialVersionEntity version() {
        return version(VERSION, MaterialVersionStatus.AVAILABLE);
    }

    private static MaterialVersionEntity version(UUID id, MaterialVersionStatus status) {
        var version = new MaterialVersionEntity(id, MATERIAL, 1, "v1", ACTOR, NOW);
        version.submit("fingerprint", NOW);
        version.approve();
        version.activate(NOW);
        if (status == MaterialVersionStatus.OFF_SHELF) {
            version.offShelf(NOW);
        }
        return version;
    }
}
