package io.github.iy88.project2.material;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.kernel.MaterialViews;
import io.github.iy88.project2.material.kernel.PageQuery;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;
import io.github.iy88.project2.material.workbench.MaterialWorkbench;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/** Workbench, review queue and draft picker projections. */
class MaterialWorkbenchTest {
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private final MaterialVersionRepository versions = mock(MaterialVersionRepository.class);
    private final MaterialFileRepository files = mock(MaterialFileRepository.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<CoursePorts> courses = mock(ObjectProvider.class);
    private final CoursePorts ports = mock(CoursePorts.class);
    private final MaterialWorkbench workbench = new MaterialWorkbench(versions, files, courses);

    @BeforeEach
    void setup() {
        when(courses.getIfAvailable()).thenReturn(ports);
    }

    @Test
    void managedListUsesTheLatestVersionAndItsActivePointer() {
        MaterialEntity material = new MaterialEntity(UUID.randomUUID(), "Notes", ACTOR, NOW);
        MaterialVersionEntity available = new MaterialVersionEntity(UUID.randomUUID(), material.id(), 2, "v2", ACTOR,
                NOW);
        available.submit("fp", NOW);
        available.approve();
        available.activate(NOW);
        MaterialVersionEntity editing = new MaterialVersionEntity(UUID.randomUUID(), material.id(), 3, "v3", ACTOR,
                NOW);
        when(versions.latestManaged(ACTOR, false, null, null, new PageQuery(1, 20)))
                .thenReturn(List.<Object[]>of(new Object[]{available, material}));
        when(versions.latestManaged(ACTOR, true, "name", MaterialVersionStatus.AVAILABLE, new PageQuery(1, 20)))
                .thenReturn(List.<Object[]>of(new Object[]{available, material}, new Object[]{editing, material}));
        when(versions.countManaged(ACTOR, false, null, null)).thenReturn(2L);
        when(versions.availableByMaterialIds(any())).thenReturn(List.of(available));

        MaterialViews.WorkbenchPage page = workbench.listManaged(ACTOR, false, null, null, new PageQuery(1, 20));
        assertEquals(1, page.items().size());
        assertEquals(available.id(), page.items().getFirst().activeVersionId());
        assertEquals(2, page.items().getFirst().activeVersionNo());
        assertEquals(NOW, page.items().getFirst().updatedAt());
        MaterialViews.WorkbenchPage admin = workbench.listManaged(ACTOR, true, "name",
                MaterialVersionStatus.AVAILABLE, new PageQuery(1, 20));
        assertEquals(2, admin.items().size());
        assertEquals(editing.id(), admin.items().get(1).versionId());
    }

    @Test
    void submittedVersionUsesSubmittedOrCreatedTimeAsUpdate() {
        MaterialEntity material = new MaterialEntity(UUID.randomUUID(), "Notes", ACTOR, NOW);
        MaterialVersionEntity submitted = new MaterialVersionEntity(UUID.randomUUID(), material.id(), 1, "v1", ACTOR,
                NOW.plusSeconds(5));
        submitted.submit("fp", NOW);
        MaterialVersionEntity created = new MaterialVersionEntity(UUID.randomUUID(), material.id(), 2, "v2", ACTOR,
                NOW);
        when(versions.reviewQueue(any(), any(), any()))
                .thenReturn(List.<Object[]>of(new Object[]{submitted, material}, new Object[]{created, material}));
        when(versions.countReviewQueue(any(), any())).thenReturn(2L);
        when(versions.availableByMaterialIds(any())).thenReturn(List.of());

        MaterialViews.WorkbenchPage page = workbench.reviewQueue(null, null, new PageQuery(1, 20));

        assertEquals(2, page.items().size());
        assertEquals(NOW, page.items().get(0).updatedAt());
        assertEquals(NOW, page.items().get(1).updatedAt());
    }

    @Test
    void pickerRequiresTheDraftContextAndReturnsLogicalFiles() {
        UUID courseId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        MaterialFileEntity file = new MaterialFileEntity(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "notes.pdf", "application/pdf", 12, NOW);
        MaterialEntity material = new MaterialEntity(UUID.randomUUID(), "Notes", ACTOR, NOW);
        when(files.picker(ACTOR, false, "notes", 0, 20))
                .thenReturn(List.<Object[]>of(new Object[]{file, material}));
        when(files.countPicker(ACTOR, false, "notes")).thenReturn(1L);

        MaterialViews.PickerPage page = workbench.picker(ACTOR, false, courseId, contentId, 3, "notes",
                new PageQuery(1, 20));

        assertEquals(1, page.items().size());
        assertEquals(material.id(), page.items().getFirst().logicalFileId());
        verify(ports).requireDraftAccess(new CoursePorts.Subject(ACTOR),
                new CoursePorts.DraftAccessContext(courseId, contentId, 3));
    }

    @Test
    void pickerFailsUnavailableWhenTheCoursePortIsMissing() {
        when(courses.getIfAvailable()).thenReturn(null);
        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> workbench.picker(ACTOR, false, UUID.randomUUID(), UUID.randomUUID(), 1, null,
                        new PageQuery(1, 20)));
        assertEquals("DEPENDENCY_UNAVAILABLE", failure.code());
        verify(files, org.mockito.Mockito.never()).picker(any(), org.mockito.ArgumentMatchers.anyBoolean(), any(),
                anyInt(), anyInt());
    }
}
