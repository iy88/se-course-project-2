package io.github.iy88.project2.material;

import io.github.iy88.project2.core.recovery.RecoveryChange;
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
    private final CoursePorts ports = mock(CoursePorts.class);
    private final MaterialTasks tasks = mock(MaterialTasks.class);
    private final PublicationPort publicationPort = mock(PublicationPort.class);
    private MaterialTakedowns service;

    @BeforeEach
    void setup() {
        service = new MaterialTakedowns(materials, versions, takedowns, changes, accounts,
                mock(io.github.iy88.project2.material.version.MaterialFileRepository.class),
                mock(io.github.iy88.project2.material.upload.MaterialObjectRepository.class),
                tasks, ports, publicationPort);
        when(publicationPort.lockLatestReceipt(any())).thenReturn(Optional.empty());
        when(accounts.summary(any())).thenReturn(null);
        when(ports.activeProjection(any(), any())).thenReturn(new CoursePorts.ActiveProjection(List.of(), List.of(),
                List.of(), List.of()));
    }

    @Test
    void replayRemovesOnlyTheRecordedPublication() {
        var material = material();
        var target = version();
        var change = new RecoveryChange(UUID.randomUUID(), RecoveryChange.Action.TAKE_DOWN, ADMIN,
                MATERIAL, VERSION, material.sourceRevision(), NOW,
                new RecoveryChange.Decision(REQUEST, "ADMIN", "approved", "fp", null));
        var request = request(MaterialTakedownStatus.OPEN);
        request.confirm("fp", "{}", NOW);
        when(takedowns.find(REQUEST, true)).thenReturn(Optional.of(request));
        var impact = new CoursePorts.TakedownImpact(List.of(), "fp");
        when(ports.takedownImpact(MATERIAL, VERSION)).thenReturn(impact);
        when(ports.recheckAndApplyTakedown(MATERIAL, VERSION, "fp")).thenReturn(impact);
        when(materials.require(MATERIAL, true)).thenReturn(material);
        when(versions.available(MATERIAL, true)).thenReturn(Optional.of(target));
        service.restoreTakedown(change);
        assertEquals(MaterialVersionStatus.OFF_SHELF, target.status());
        verify(publicationPort).visibilityChanged();
        var newer = version(OTHER_VERSION, MaterialVersionStatus.AVAILABLE);
        when(versions.available(MATERIAL, true)).thenReturn(Optional.of(newer));
        assertThrows(IllegalStateException.class, () -> service.restoreTakedown(change));
        assertEquals(MaterialVersionStatus.AVAILABLE, newer.status());
    }

    @Test
    void replayRestoresFinalApprovalOverEarlierConfirmationOnly() {
        var original = request(MaterialTakedownStatus.OPEN);
        var target = version();
        var earlier = new CoursePorts.TakedownImpact(List.of(), "A");
        var later = new CoursePorts.TakedownImpact(List.of(), "B");
        when(takedowns.require(REQUEST, false)).thenReturn(original);
        when(takedowns.require(REQUEST, true)).thenReturn(original);
        when(materials.require(MATERIAL, true)).thenReturn(material());
        when(versions.require(VERSION, false)).thenReturn(target);
        when(versions.require(VERSION, true)).thenReturn(target);
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(target));
        when(versions.available(MATERIAL, true)).thenReturn(Optional.of(target));
        when(ports.takedownImpact(MATERIAL, VERSION)).thenReturn(earlier, later, earlier);
        when(ports.recheckAndApplyTakedown(MATERIAL, VERSION, "B")).thenReturn(later);
        when(ports.recheckAndApplyTakedown(MATERIAL, VERSION, "A")).thenReturn(earlier);
        var events = new java.util.ArrayList<RecoveryChange>();
        service.setApplicationEventPublisher(event -> events.add((RecoveryChange) event));
        service.confirm(ACTOR, false, REQUEST, "A", NOW.plusSeconds(1));
        var backup = request(MaterialTakedownStatus.OPEN);
        backup.confirm("A", original.impactSnapshot(), original.impactConfirmedAt());
        service.confirm(ACTOR, false, REQUEST, "B", NOW.plusSeconds(2));
        service.decide(ADMIN, "ADMIN", REQUEST, "APPROVE", "approved", "B", NOW.plusSeconds(3));
        var change = events.getFirst();
        var restored = version();
        when(materials.require(MATERIAL, true)).thenReturn(material());
        when(versions.available(MATERIAL, true)).thenReturn(Optional.of(restored));
        for (int seconds : List.of(2, 4)) {
            var conflict = request(MaterialTakedownStatus.OPEN);
            conflict.confirm("C", "{}", NOW.plusSeconds(seconds));
            when(takedowns.find(REQUEST, true)).thenReturn(Optional.of(conflict));
            assertThrows(IllegalStateException.class, () -> service.restoreTakedown(change));
            assertEquals("C", conflict.impactFingerprint());
            assertEquals(MaterialVersionStatus.AVAILABLE, restored.status());
        }
        when(takedowns.find(REQUEST, true)).thenReturn(Optional.of(backup));
        service.restoreTakedown(change);
        assertEquals("B", backup.impactFingerprint());
        assertEquals(original.impactConfirmedAt(), backup.impactConfirmedAt());
        assertEquals(original.impactSnapshot(), backup.impactSnapshot());
        assertEquals(MaterialTakedownStatus.APPROVED, backup.status());
        assertEquals(MaterialVersionStatus.OFF_SHELF, restored.status());
        verify(ports).recheckAndApplyTakedown(MATERIAL, VERSION, "A");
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
    void approvalRetiresThePublishedScopeAndAdvancesVisibilityInTheCallersTransaction() {
        MaterialTakedownEntity request = request(MaterialTakedownStatus.OPEN);
        request.confirm("fp", "{\"fingerprint\":\"fp\"}", NOW);
        MaterialVersionEntity target = version();
        MaterialEntity material = material();
        material.advanceSourceRevision();
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, MATERIAL, VERSION, 1,
                "hash");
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
        version.approve("hash");
        version.activate(NOW);
        if (status == MaterialVersionStatus.OFF_SHELF) {
            version.offShelf(NOW);
        }
        return version;
    }
}
