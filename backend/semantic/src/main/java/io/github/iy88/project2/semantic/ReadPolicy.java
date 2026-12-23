package io.github.iy88.project2.semantic;

import io.github.iy88.project2.contracts.semantic.SemanticAccountPort;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort.CourseEntry;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
record ReadPolicy(SemanticAccountPort accounts, SemanticCourseCatalogPort catalog,
        SemanticSourcePort source, Corpora corpora, SemanticSettings settings) {

    Corpus current(UUID account) {
        if (!settings.enabled()) {
            throw new SemanticViews.Missing();
        }
        if (!accounts.eligibleAccounts(List.of(account)).contains(account)) {
            throw new SemanticViews.Forbidden();
        }
        String generation = source.currentGeneration();
        return generation == null ? null : corpora.findById(generation).orElse(null);
    }

    Map<UUID, CourseEntry> visible(UUID account, Collection<UUID> ids) {
        return ids.isEmpty() ? Map.of() : catalog.readCurrent(account, ids).stream()
                .collect(Collectors.toMap(CourseEntry::courseId, Function.identity()));
    }

    void require(UUID account, UUID course, UUID section) {
        if (course == null) {
            return;
        }
        var current = visible(account, List.of(course)).get(course);
        if (current == null || section != null && current.sections().stream()
                .noneMatch(s -> s.sectionId().equals(section))) {
            throw new SemanticViews.Missing();
        }
    }
}
