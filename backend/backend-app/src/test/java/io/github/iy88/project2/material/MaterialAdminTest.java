package io.github.iy88.project2.material;

import io.github.iy88.project2.material.admin.MaterialAdmin;
import io.github.iy88.project2.material.audit.MaterialChangeLogRepository;
import io.github.iy88.project2.material.kernel.MaterialAccounts;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Administrator material governance: maintainer handover and binding restriction. */
class MaterialAdminTest {
    private static final UUID ADMIN = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID TEACHER = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");

    private final MaterialRepository materials = mock(MaterialRepository.class);
    private final MaterialChangeLogRepository changes = mock(MaterialChangeLogRepository.class);
    private final MaterialAccounts accounts = mock(MaterialAccounts.class);
    private MaterialAdmin service;

    @BeforeEach
    void setup() {
        service = new MaterialAdmin(materials, changes, accounts);
        when(accounts.summary(any())).thenReturn(null);
    }

    @Test
    void anIneligibleAccountCannotBecomeMaintainer() {
        when(materials.require(MATERIAL, true)).thenReturn(material());
        when(accounts.eligibleMaintainer(TEACHER)).thenReturn(false);

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> service.changeMaintainer(ADMIN, MATERIAL, TEACHER, "reason", NOW));
        assertEquals("MAINTAINER_INELIGIBLE", failure.code());
        verify(changes, never()).persist(any());
    }

    @Test
    void changingTheMaintainerIsRecorded() {
        MaterialEntity material = material();
        when(materials.require(MATERIAL, true)).thenReturn(material);
        when(accounts.eligibleMaintainer(TEACHER)).thenReturn(true);

        var view = service.changeMaintainer(ADMIN, MATERIAL, TEACHER, "handover", NOW);

        assertEquals(TEACHER, material.currentMaintainerId());
        assertEquals(MATERIAL, view.materialId());
        verify(changes).persist(any());
    }

    @Test
    void restrictionUsesSetSemanticsAndIsAuditedOnlyOnChange() {
        MaterialEntity material = material();
        when(materials.require(MATERIAL, true)).thenReturn(material);

        service.restrict(ADMIN, MATERIAL, true, NOW);
        assertTrue(material.restrictNewBinding());
        service.restrict(ADMIN, MATERIAL, true, NOW);

        verify(changes).persist(any());
    }

    private static MaterialEntity material() {
        return new MaterialEntity(MATERIAL, "Notes", ADMIN, NOW);
    }
}
