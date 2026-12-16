package io.github.iy88.project2.material.access;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialRepository;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Batch title lookup for learning records. A title is returned only for a logical material that
 * is currently openable and has a current published course binding; missing, taken-down or
 * unbound materials are omitted from the map.
 */
@Component
public class MaterialRecordTitlesAdapter implements LearningPorts.MaterialRecordTitles {
    private final MaterialRepository materials;
    private final ObjectProvider<CoursePorts> courses;

    public MaterialRecordTitlesAdapter(MaterialRepository materials, ObjectProvider<CoursePorts> courses) {
        this.materials = materials;
        this.courses = courses;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, String> readCurrentTitles(UUID viewerAccountId, List<UUID> materialIds) {
        if (viewerAccountId == null || materialIds == null || materialIds.isEmpty()) {
            return Map.of();
        }
        List<UUID> ids = materialIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        CoursePorts ports = courses.getIfAvailable();
        if (ports == null) {
            throw MaterialFailure.unavailable("Course bindings are temporarily unavailable.");
        }
        Map<UUID, String> openable = new HashMap<>();
        for (MaterialEntity material : materials.openableByIds(ids)) {
            openable.put(material.id(), material.name());
        }
        CoursePorts.ActiveProjection projection = ports.activeProjection(List.of(), ids);
        Set<UUID> bound = new HashSet<>();
        for (CoursePorts.Binding binding : projection.sectionBindings()) {
            if (binding != null && binding.materialId() != null) {
                bound.add(binding.materialId());
            }
        }
        Map<UUID, String> titles = new LinkedHashMap<>();
        for (UUID id : ids) {
            String title = openable.get(id);
            if (title != null && bound.contains(id)) {
                titles.put(id, title);
            }
        }
        return Map.copyOf(titles);
    }
}
