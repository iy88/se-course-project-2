package io.github.iy88.project2.semantic;

import io.github.iy88.project2.contracts.semantic.SemanticSourcePort;
import io.github.iy88.project2.semantic.ExactNeighbors.Family;
import io.github.iy88.project2.semantic.async.PageResult;
import io.github.iy88.project2.semantic.async.PreparedPage;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.Set;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
record NetworkProjection(Corpora corpora, VectorIndex index, ExactNeighbors query, SemanticSettings settings,
        SemanticSourcePort source, JdbcTemplate jdbc, JsonMapper json) {
    record Progress(long revision, String after, double threshold, int courseK, int localK, int crossK) { }

    PreparedPage prepare(String gen, long revision, UUID batch, String checkpoint) {
        if (!gen.equals(source.currentGeneration())) {
            return PageResult::complete;
        }
        var progress = checkpoint == null ? progress(revision, "") : json.readValue(checkpoint, Progress.class);
        if (!progress.equals(progress(revision, progress.after()))) {
            return PageResult::discard;
        }
        var nodes = index.page(gen, revision, progress.after(), settings.batch, false);
        var rows = new ArrayList<Object[]>();
        var reusable = reuseLocal(gen, revision, batch, nodes, rows);
        for (var family : Family.values()) {
            var candidates = nodes.stream().filter(n -> n.digest() != null)
                    .filter(n -> family != Family.SECTION_LOCAL || !reusable.contains(n.key()))
                    .filter(n -> (n.section() == null) == (family == Family.COURSE)).toList();
            var neighbors = query.nearest(gen, revision, candidates, family, limit(family));
            neighbors.forEach((key, hits) -> append(rows, batch, family, key, hits));
        }
        return () -> {
            if (!gen.equals(source.currentGeneration())) {
                return PageResult.complete();
            }
            if (!rows.isEmpty()) {
                jdbc.batchUpdate("""
                        insert into semantic_network_neighbor(network_projection_id,neighbor_family,
                            source_node_key,target_node_key,rank,similarity) values (?,?,?,?,?,?)
                        """, rows);
            }
            if (nodes.size() == settings.batch) {
                return PageResult.next(json.writeValueAsString(progress(revision, nodes.getLast().key())));
            }
            var head = corpora.lock(gen);
            head.publish(batch, revision, settings.threshold);
            head.localK = settings.localK;
            return PageResult.complete();
        };
    }

    // A course change closes all its intervals in one write, so a section
    // spanning both revisions proves the entire local candidate set is identical.
    private Set<String> reuseLocal(String gen, long revision, UUID batch, List<VectorNode> nodes, List<Object[]> rows) {
        var sections = nodes.stream().filter(n -> n.section() != null).map(VectorNode::key).toList();
        if (sections.isEmpty()) {
            return Set.of();
        }
        var head = corpora.findById(gen).orElseThrow();
        if (head.networkRevision == null || head.networkRevision > revision
                || head.minimumSimilarity != settings.threshold || !Integer.valueOf(settings.localK).equals(head.localK)) {
            return Set.of();
        }
        var sql = new NamedParameterJdbcTemplate(jdbc);
        var keys = new java.util.HashSet<String>();
        sql.query("""
                select p.node_key, e.target_node_key, e.rank, e.similarity
                from semantic_vector_projection p left join semantic_network_neighbor e
                on e.network_projection_id=:previous and e.source_node_key=p.node_key
                and e.neighbor_family='SECTION_LOCAL'
                where p.node_key in (:keys) and p.valid_from<=:before and
                """ + VectorIndex.ACTIVE, VectorIndex.at(gen, revision).addValue("previous", head.networkProjectionId)
                .addValue("before", head.networkRevision).addValue("keys", sections), rs -> {
                    keys.add(rs.getString(1));
                    if (rs.getString(2) != null) {
                        rows.add(new Object[] {batch, Family.SECTION_LOCAL.name(), rs.getString(1), rs.getString(2),
                                rs.getInt(3), rs.getDouble(4)});
                    }
                });
        return keys;
    }

    private Progress progress(long revision, String key) {
        return new Progress(revision, key, settings.threshold, settings.courseK, settings.localK, settings.crossK);
    }

    private int limit(Family family) {
        return switch (family) {
            case COURSE -> settings.courseK;
            case SECTION_LOCAL -> settings.localK;
            case SECTION_CROSS -> settings.crossK;
        };
    }

    private static void append(List<Object[]> rows, UUID batch, Family family, String key, List<Neighbor> hits) {
        int rank = 0;
        for (var hit : hits) {
            rows.add(new Object[] {batch, family.name(), key, hit.target(), ++rank, hit.similarity()});
        }
    }
}
