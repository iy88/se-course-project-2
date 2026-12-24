package io.github.iy88.project2.semantic;

import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.SourceManifestRef;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.SourceManifestUnavailable;
import io.github.iy88.project2.semantic.async.PageResult;
import io.github.iy88.project2.semantic.async.PreparedPage;
import io.github.iy88.project2.semantic.async.SemanticDirty;
import io.github.iy88.project2.semantic.async.SemanticTaskType;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
record VectorProjection(SemanticSourcePort source, SemanticCourseCatalogPort catalog, VectorIndex index,
        Corpora corpora, SemanticDirty dirty, SemanticSettings settings, JsonMapper json) {

    private enum SourceStatus {
        CURRENT, UNAVAILABLE, REPLACED
    }

    PreparedPage prepare(String key, String checkpoint) {
        String gen = source.currentGeneration();
        if (gen == null) {
            return PageResult::unavailable;
        }
        if ("*".equals(key)) {
            return rebuild(gen, checkpoint);
        }
        UUID course = UUID.fromString(key);
        return checkpoint == null ? freeze(gen, course) : advance(gen, course,
                json.readValue(checkpoint, SectionAggregation.class));
    }

    private PreparedPage rebuild(String gen, String checkpoint) {
        UUID after = checkpoint == null ? null : json.readValue(checkpoint, UUID.class);
        // Read pending IDs first so a concurrent first publication cannot fall between scans.
        var waiting = new java.util.HashSet<>(catalog.scanPendingFirstPublications(after, settings.batch));
        var ready = new java.util.HashSet<>(index.mappedCourses(gen, after, settings.batch));
        catalog.scanCurrent(after, settings.batch).forEach(course -> ready.add(course.courseId()));
        waiting.removeAll(ready);
        // PostgreSQL sorts UUIDs as unsigned values.
        var page = java.util.stream.Stream.concat(ready.stream(), waiting.stream())
                .sorted(java.util.Comparator.comparing(UUID::toString)).limit(settings.batch).toList();
        return () -> {
            if (!gen.equals(source.currentGeneration())) {
                return PageResult.discard();
            }
            for (UUID id : page) {
                if (waiting.contains(id)) {
                    dirty.awaitFirstPublication(id);
                } else {
                    dirty.mark(SemanticTaskType.VECTOR, id.toString());
                }
            }
            if (page.size() == settings.batch) {
                return PageResult.next(json.writeValueAsString(page.getLast()));
            }
            corpora.initialize(gen);
            var head = corpora.lock(gen);
            dirty.mark(SemanticTaskType.NETWORK, gen, gen, head.corpusRevision);
            dirty.markRecovery(gen, head.corpusRevision);
            return PageResult.complete();
        };
    }

    private PreparedPage freeze(String gen, UUID course) {
        try {
            var manifest = source.freezePublishedVectorManifest(course, gen);
            if (manifest.isPresent()) {
                String checkpoint = json.writeValueAsString(new SectionAggregation(manifest.get()));
                return () -> PageResult.next(checkpoint);
            }
        } catch (SourceManifestUnavailable lost) {
            return () -> pendingResult(generationStatus(gen));
        }
        if (!catalog.readCurrent(List.of(course)).isEmpty()) {
            return () -> pendingResult(generationStatus(gen));
        }
        return () -> publish(gen, course, null, new SectionAggregation.Result(List.of(), List.of()));
    }

    private PreparedPage advance(String gen, UUID course, SectionAggregation partial) {
        var ref = partial.ref();
        if (!ref.modelGeneration().equals(gen) || !ref.courseId().equals(course)) {
            return PageResult::discard;
        }
        try {
            var page = source.readFrozenVectorPage(ref, partial.cursor(), settings.batch);
            var next = partial.accept(page);
            if (!page.complete()) {
                String checkpoint = json.writeValueAsString(next);
                return () -> PageResult.next(checkpoint);
            }
            var current = catalog.readCurrent(List.of(course)).stream().filter(c ->
                    c.contentId().equals(ref.contentId()) && c.publicationEpoch() == ref.publicationEpoch()).findFirst();
            if (current.isEmpty()) {
                return PageResult::discard;
            }
            var output = next.finish(current.get());
            return () -> publish(gen, course, ref, output);
        } catch (SourceManifestUnavailable lost) {
            // A frozen read can fail during repair or because a successor replaced its manifest.
            return () -> pendingResult(sourceStatus(gen, course, ref));
        }
    }

    private PageResult publish(String gen, UUID course, SourceManifestRef ref, SectionAggregation.Result result) {
        corpora.initialize(gen);
        Corpus head = corpora.lock(gen);
        SourceStatus status = sourceStatus(gen, course, ref);
        if (status != SourceStatus.CURRENT) {
            return pendingResult(status);
        }
        var before = index.byCourses(gen, head.corpusRevision, List.of(course));
        if (!before.equals(result.nodes())) {
            index.replace(gen, ++head.corpusRevision, course, result.nodes(), result.values());
            refresh(gen, head.corpusRevision);
        }
        return PageResult.complete();
    }

    private SourceStatus sourceStatus(String gen, UUID course, SourceManifestRef ref) {
        var status = publicationStatus(gen, course, ref);
        if (status != SourceStatus.CURRENT) {
            return status;
        }
        try {
            var current = source.freezePublishedVectorManifest(course, gen);
            if (Objects.equals(ref, current.orElse(null))) {
                return SourceStatus.CURRENT;
            }
            if (current.isPresent()) {
                return SourceStatus.REPLACED;
            }
        } catch (SourceManifestUnavailable lost) {
            return recheckUnavailable(gen, course, ref);
        }
        return recheckUnavailable(gen, course, ref);
    }

    private SourceStatus recheckUnavailable(String gen, UUID course, SourceManifestRef ref) {
        // The catalog may have advanced while the source was checking the active scope.
        return publicationStatus(gen, course, ref) == SourceStatus.REPLACED
                ? SourceStatus.REPLACED : SourceStatus.UNAVAILABLE;
    }

    private SourceStatus publicationStatus(String gen, UUID course, SourceManifestRef ref) {
        var generation = generationStatus(gen);
        if (generation != SourceStatus.CURRENT) {
            return generation;
        }
        var current = catalog.readCurrent(List.of(course)).stream().findFirst();
        boolean samePublication = ref == null ? current.isEmpty() : current.filter(entry ->
                entry.contentId().equals(ref.contentId()) && entry.publicationEpoch() == ref.publicationEpoch())
                .isPresent();
        return samePublication ? SourceStatus.CURRENT : SourceStatus.REPLACED;
    }

    private SourceStatus generationStatus(String gen) {
        String current = source.currentGeneration();
        if (current == null) {
            return SourceStatus.UNAVAILABLE;
        }
        return gen.equals(current) ? SourceStatus.CURRENT : SourceStatus.REPLACED;
    }

    private static PageResult pendingResult(SourceStatus status) {
        return status == SourceStatus.REPLACED ? PageResult.discard() : PageResult.unavailable();
    }

    private void refresh(String gen, long revision) {
        dirty.mark(SemanticTaskType.NETWORK, gen, gen, revision);
        dirty.mark(SemanticTaskType.CORPUS, gen, gen, revision);
    }
}
