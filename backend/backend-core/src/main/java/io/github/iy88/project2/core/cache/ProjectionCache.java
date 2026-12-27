package io.github.iy88.project2.core.cache;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Read-through cache for immutable, version-addressed lists. Callers resolve live publication
 * and access policy separately. A partial miss must be handled by a single batched loader.
 */
public interface ProjectionCache {
    ProjectionCache DIRECT = new ProjectionCache() { };

    default <T> Map<UUID, List<T>> load(String family, List<UUID> versions, Class<T> type,
            Function<List<UUID>, Map<UUID, List<T>>> loader) {
        return versions.isEmpty() ? Map.of() : loader.apply(versions);
    }

    default <T> List<T> list(String family, UUID version, Class<T> type, Supplier<List<T>> loader) {
        return load(family, List.of(version), type, ids -> Map.of(version, loader.get())).get(version);
    }
}
