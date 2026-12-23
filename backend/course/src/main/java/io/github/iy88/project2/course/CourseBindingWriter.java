package io.github.iy88.project2.course;

import io.github.iy88.project2.course.CourseAuthoringService.BindingInput;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Applies validated course or section material bindings to a draft content row. */
final class CourseBindingWriter {
    private final CourseRepository repo;

    CourseBindingWriter(CourseRepository repo) {
        this.repo = repo;
    }

    void apply(CourseContentEntity draft, UUID actorId, List<BindingInput> inputs) {
        Set<UUID> sectionIds = new HashSet<>();
        for (CourseSectionEntity section : repo.sections(draft.id)) {
            sectionIds.add(section.sectionId);
        }
        Map<String, BindingInput> requested = validateInputs(inputs, sectionIds);
        Map<String, CourseBindingEntity> existing = existingBindings(draft.id);
        removeUnrequested(draft.id, requested, existing);
        repo.flush();
        Instant now = Instant.now();
        addNewBindings(draft.id, actorId, requested, existing, now);
        repo.flush();
    }

    private static Map<String, BindingInput> validateInputs(List<BindingInput> inputs, Set<UUID> sectionIds) {
        Map<String, BindingInput> requested = new LinkedHashMap<>();
        for (BindingInput input : inputs) {
            String type = input.targetType();
            if (!"COURSE".equals(type) && !"SECTION".equals(type)) {
                throw CourseFailure.badRequest("INVALID_BINDING", "Invalid binding target.");
            }
            if ("COURSE".equals(type) && input.targetId() != null) {
                throw CourseFailure.badRequest("INVALID_BINDING", "A course binding has no section target.");
            }
            if ("SECTION".equals(type) && (input.targetId() == null || !sectionIds.contains(input.targetId()))) {
                throw CourseFailure.badRequest("INVALID_BINDING",
                        "Binding section is not part of this draft.");
            }
            if (input.materialId() == null) {
                throw CourseFailure.badRequest("INVALID_BINDING", "Material is required.");
            }
            String key = key(type, input.targetId(), input.materialId());
            if (requested.putIfAbsent(key, input) != null) {
                throw CourseFailure.badRequest("INVALID_BINDING", "Duplicate binding.");
            }
        }
        return requested;
    }

    private Map<String, CourseBindingEntity> existingBindings(UUID contentId) {
        Map<String, CourseBindingEntity> existing = new HashMap<>();
        for (CourseBindingEntity binding : repo.bindings(contentId)) {
            existing.put(key(binding.targetType, binding.targetId, binding.materialId), binding);
        }
        return existing;
    }

    private void removeUnrequested(UUID contentId, Map<String, BindingInput> requested,
            Map<String, CourseBindingEntity> existing) {
        for (Map.Entry<String, CourseBindingEntity> entry : existing.entrySet()) {
            if (requested.containsKey(entry.getKey())) {
                continue;
            }
            CourseBindingEntity binding = entry.getValue();
            if ("SECTION".equals(binding.targetType) && repo.references(contentId, binding.targetId).stream()
                    .anyMatch(reference -> binding.materialId.equals(reference.materialId))) {
                throw CourseFailure.conflict("BINDING_STILL_REFERENCED",
                        "The binding is still used by a section reference.",
                        Map.of("bindingId", binding.id, "materialId", binding.materialId));
            }
            repo.remove(binding);
        }
    }

    private void addNewBindings(UUID contentId, UUID actorId, Map<String, BindingInput> requested,
            Map<String, CourseBindingEntity> existing, Instant now) {
        for (Map.Entry<String, BindingInput> entry : requested.entrySet()) {
            if (existing.containsKey(entry.getKey())) {
                continue;
            }
            BindingInput input = entry.getValue();
            CourseBindingEntity binding = new CourseBindingEntity();
            binding.id = UUID.randomUUID();
            binding.contentId = contentId;
            binding.targetType = input.targetType();
            binding.targetId = input.targetId();
            binding.materialId = input.materialId();
            binding.createdBy = actorId;
            binding.createdAt = now;
            repo.persist(binding);
        }
    }

    private static String key(String type, UUID targetId, UUID materialId) {
        return type + "|" + targetId + "|" + materialId;
    }
}
