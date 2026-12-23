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

    PreparedPage prepare(String key, String checkpoint) {
        String gen = source.currentGeneration();
        if (gen == null) {
            return PageResult::complete;
        }
        if ("*".equals(key)) {
            return rebuild(gen, checkpoint);
        }
        UUID course = UUID.fromString(key);
        try {
            return checkpoint == null ? freeze(gen, course) : advance(gen, course,
                    json.readValue(checkpoint, SectionAggregation.class));
        } catch (SourceManifestUnavailable lost) {
            return PageResult::discard;
        }
    }

    private PreparedPage rebuild(String gen, String checkpoint) {
        UUID after = checkpoint == null ? null : json.readValue(checkpoint, UUID.class);
        // Both scans use PostgreSQL's unsigned UUID order. A signed UUID comparison would skip courses.
        var published = catalog.scanCurrent(after, settings.batch).stream().map(c -> c.courseId());
        var mapped = index.mappedCourses(gen, after, settings.batch).stream();
        var page = java.util.stream.Stream.concat(published, mapped).map(UUID::toString)
                .distinct().sorted().limit(settings.batch).toList();
        return () -> {
            if (!gen.equals(source.currentGeneration())) {
                return PageResult.discard();
            }
            page.forEach(id -> dirty.mark(SemanticTaskType.VECTOR, id));
            if (page.size() == settings.batch) {
                return PageResult.next(json.writeValueAsString(page.getLast()));
            }
            corpora.initialize(gen);
            var head = corpora.lock(gen);
            refresh(gen, head.corpusRevision);
            return PageResult.complete();
        };
    }

    private PreparedPage freeze(String gen, UUID course) {
        var manifest = source.freezePublishedVectorManifest(course, gen);
        if (manifest.isPresent()) {
            String checkpoint = json.writeValueAsString(new SectionAggregation(manifest.get()));
            return () -> PageResult.next(checkpoint);
        }
        if (!catalog.readCurrent(List.of(course)).isEmpty()) {
            return PageResult::discard;
        }
        return () -> publish(gen, course, null, new SectionAggregation.Result(List.of(), List.of()));
    }

    private PreparedPage advance(String gen, UUID course, SectionAggregation partial) {
        var ref = partial.ref();
        if (!ref.modelGeneration().equals(gen) || !ref.courseId().equals(course)) {
            return PageResult::discard;
        }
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
    }

    private PageResult publish(String gen, UUID course, SourceManifestRef ref, SectionAggregation.Result result) {
        corpora.initialize(gen);
        Corpus head = corpora.lock(gen);
        if (!matchesCurrentPublication(gen, course, ref)) {
            return PageResult.discard();
        }
        var before = index.byCourses(gen, head.corpusRevision, List.of(course));
        if (!before.equals(result.nodes())) {
            index.replace(gen, ++head.corpusRevision, course, result.nodes(), result.values());
            refresh(gen, head.corpusRevision);
        }
        return PageResult.complete();
    }

    private boolean matchesCurrentPublication(String gen, UUID course, SourceManifestRef ref) {
        if (!gen.equals(source.currentGeneration())) {
            return false;
        }
        var current = catalog.readCurrent(List.of(course)).stream().findFirst();
        if (ref == null && current.isPresent() || ref != null && current.filter(entry ->
                entry.contentId().equals(ref.contentId()) && entry.publicationEpoch() == ref.publicationEpoch())
                .isEmpty()) {
            return false;
        }
        try {
            return Objects.equals(ref, source.freezePublishedVectorManifest(course, gen).orElse(null));
        } catch (SourceManifestUnavailable lost) {
            return false;
        }
    }

    private void refresh(String gen, long revision) {
        dirty.mark(SemanticTaskType.NETWORK, gen, gen, revision);
        dirty.mark(SemanticTaskType.CORPUS, gen, gen, revision);
    }
}
