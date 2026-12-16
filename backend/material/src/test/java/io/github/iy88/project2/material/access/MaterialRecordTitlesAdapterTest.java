package io.github.iy88.project2.material.access;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialRepository;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Current material titles for learning records through the production port bean. */
class MaterialRecordTitlesAdapterTest {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID SECOND = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID MISSING = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static final UUID UNRELATED = UUID.fromString("00000000-0000-4000-8000-000000000005");
    private static final UUID COURSE = UUID.fromString("00000000-0000-4000-8000-000000000006");
    private static final UUID CONTENT = UUID.fromString("00000000-0000-4000-8000-000000000007");
    private static final UUID SECTION = UUID.fromString("00000000-0000-4000-8000-000000000008");
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");

    private final MaterialRepository materials = mock(MaterialRepository.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<CoursePorts> courses = mock(ObjectProvider.class);
    private final CoursePorts ports = mock(CoursePorts.class);
    private MaterialRecordTitlesAdapter adapter;

    @BeforeEach
    void setup() {
        adapter = new MaterialRecordTitlesAdapter(materials, courses);
        when(courses.getIfAvailable()).thenReturn(ports);
    }

    @Test
    void emptyInputReturnsAnEmptyMapWithoutReadingDependencies() {
        assertEquals(Map.of(), adapter.readCurrentTitles(ACTOR, List.of()));
        assertEquals(Map.of(), adapter.readCurrentTitles(ACTOR, null));
        assertEquals(Map.of(), adapter.readCurrentTitles(ACTOR, Arrays.asList((UUID) null)));
        verifyNoInteractions(materials, ports);
    }

    @Test
    void readsDeduplicatedIdsOnceAndReturnsOnlyCurrentBoundTitles() {
        MaterialEntity second = material(SECOND, "Second notes");
        MaterialEntity renamed = material(MATERIAL, "Renamed notes");
        when(materials.openableByIds(List.of(MATERIAL, SECOND))).thenReturn(List.of(second, renamed));
        when(ports.activeProjection(List.of(), List.of(MATERIAL, SECOND)))
                .thenReturn(projectionFor(MATERIAL, UNRELATED));

        Map<UUID, String> titles = adapter.readCurrentTitles(ACTOR, List.of(MATERIAL, MATERIAL, SECOND));

        assertEquals(Map.of(MATERIAL, "Renamed notes"), titles);
        verify(materials).openableByIds(List.of(MATERIAL, SECOND));
        verify(ports).activeProjection(List.of(), List.of(MATERIAL, SECOND));
    }

    @Test
    void returnsAnEmptyMapForMissingOrTakenDownMaterials() {
        when(materials.openableByIds(List.of(MISSING))).thenReturn(List.of());
        when(ports.activeProjection(List.of(), List.of(MISSING))).thenReturn(projectionFor(MISSING));

        assertTrue(adapter.readCurrentTitles(ACTOR, List.of(MISSING)).isEmpty());
        verify(materials).openableByIds(List.of(MISSING));
        verify(ports).activeProjection(List.of(), List.of(MISSING));
    }

    @Test
    void propagatesRepositoryFailure() {
        IllegalStateException failure = new IllegalStateException("database unavailable");
        when(materials.openableByIds(List.of(MATERIAL))).thenThrow(failure);

        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> adapter.readCurrentTitles(ACTOR, List.of(MATERIAL))));
        verify(ports, never()).activeProjection(anyList(), anyList());
    }

    @Test
    void propagatesCourseBindingFailure() {
        IllegalStateException failure = new IllegalStateException("course projection unavailable");
        when(materials.openableByIds(List.of(MATERIAL))).thenReturn(List.of(material(MATERIAL, "Notes")));
        when(ports.activeProjection(List.of(), List.of(MATERIAL))).thenThrow(failure);

        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> adapter.readCurrentTitles(ACTOR, List.of(MATERIAL))));
    }

    @Test
    void failsTheBatchWhenCourseBindingsProviderIsUnavailable() {
        when(courses.getIfAvailable()).thenReturn(null);

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> adapter.readCurrentTitles(ACTOR, List.of(MATERIAL)));

        assertEquals(503, failure.statusCode());
        assertEquals("DEPENDENCY_UNAVAILABLE", failure.code());
        verifyNoInteractions(materials, ports);
    }

    @Test
    void assemblesAsMaterialRecordTitlesBean() {
        new ApplicationContextRunner()
                .withUserConfiguration(MaterialRecordTitlesAdapter.class)
                .withBean(MaterialRepository.class, () -> materials)
                .withBean(CoursePorts.class, () -> ports)
                .run(context -> assertTrue(context.getBean(LearningPorts.MaterialRecordTitles.class)
                        instanceof MaterialRecordTitlesAdapter));
    }

    private static MaterialEntity material(UUID id, String name) {
        return new MaterialEntity(id, name, ACTOR, NOW);
    }

    private static CoursePorts.ActiveProjection projectionFor(UUID... materialIds) {
        List<CoursePorts.Binding> bindings = Arrays.stream(materialIds)
                .map(id -> new CoursePorts.Binding(UUID.randomUUID(),
                        new CoursePorts.SectionContext(COURSE, CONTENT, SECTION), id))
                .toList();
        return new CoursePorts.ActiveProjection(List.of(), bindings, List.of(), List.of());
    }
}
