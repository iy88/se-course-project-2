package io.github.iy88.project2.semantic;

import io.github.iy88.project2.contracts.semantic.SemanticSourcePort;
import io.github.iy88.project2.semantic.NetworkPlan.Edge;
import io.github.iy88.project2.semantic.async.PageResult;
import io.github.iy88.project2.semantic.async.PreparedPage;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
record NetworkProjection(Corpora corpora, SemanticSettings settings, SemanticSourcePort source,
        JsonMapper json, NetworkBuildStore store, MatrixNeighbors matrix) {
    record Progress(long revision, String after, double threshold, int courseK, int localK, int crossK) { }

    PreparedPage prepare(String gen, long revision, UUID batch, String checkpoint) {
        if (!gen.equals(source.currentGeneration())) {
            return PageResult::complete;
        }
        if (checkpoint == null) {
            var snapshot = store.load(gen, revision);
            if (snapshot.isPresent()) {
                var data = snapshot.get();
                var edges = new NetworkPlan(matrix, settings).build(data.current(), data.vectors(),
                        data.previous(), data.prior());
                return staged(gen, revision, batch, edges, null);
            }
        }
        var progress = checkpoint == null ? progress(revision, "") : json.readValue(checkpoint, Progress.class);
        if (!progress.equals(progress(revision, progress.after()))) {
            return PageResult::discard;
        }
        return paged(gen, revision, batch, progress.after());
    }

    private PreparedPage paged(String gen, long revision, UUID batch, String after) {
        int limit = store.pageSize(gen, revision);
        var sources = store.page(gen, revision, after, limit);
        var page = new NetworkPage(sources, settings);
        String cursor = "";
        while (!sources.isEmpty()) {
            // The source batch also serves as a candidate batch when the two cursors coincide.
            var candidates = cursor.equals(after) ? sources : store.page(gen, revision, cursor, limit);
            if (candidates.isEmpty()) {
                break;
            }
            page.merge(matrix, candidates);
            if (candidates.size() < limit) {
                break;
            }
            cursor = candidates.getLast().node().key();
        }
        String next = sources.size() == limit ? sources.getLast().node().key() : null;
        return staged(gen, revision, batch, page.edges(), next);
    }

    private PreparedPage staged(String gen, long revision, UUID batch, List<Edge> edges, String next) {
        return () -> {
            if (!gen.equals(source.currentGeneration())) {
                return PageResult.complete();
            }
            store.write(batch, edges);
            if (next != null) {
                return PageResult.next(json.writeValueAsString(progress(revision, next)));
            }
            corpora.lock(gen).publish(batch, revision, settings, NetworkBuildStore.ALGORITHM);
            return PageResult.complete();
        };
    }

    private Progress progress(long revision, String key) {
        return new Progress(revision, key, settings.threshold, settings.courseK, settings.localK, settings.crossK);
    }
}
