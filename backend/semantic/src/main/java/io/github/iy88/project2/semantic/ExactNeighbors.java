package io.github.iy88.project2.semantic;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** pgvector exact kNN. One LATERAL top-K per source, with no pair matrix in memory. */
@Repository
class ExactNeighbors {
    enum Family {
        COURSE("p.section_id is null"),
        SECTION_LOCAL("p.section_id is not null and p.course_id=s.course_id"),
        SECTION_CROSS("p.section_id is not null and p.course_id<>s.course_id");

        final String condition;
        Family(String condition) { this.condition = condition; }
    }

    private final NamedParameterJdbcTemplate sql;
    private final SemanticSettings settings;
    private final NeighborCache cache;

    ExactNeighbors(JdbcTemplate jdbc, SemanticSettings settings, NeighborCache cache) {
        sql = new NamedParameterJdbcTemplate(jdbc);
        this.settings = settings;
        this.cache = cache;
    }

    private void timeout() {
        sql.queryForObject("select set_config('statement_timeout',:ms,true)",
                Map.of("ms", String.valueOf(settings.timeoutMs)), String.class);
    }

    @Transactional(readOnly = true)
    public Map<String, List<Neighbor>> nearest(String gen, long revision, List<VectorNode> nodes, Family family, int k) {
        if (nodes.isEmpty()) {
            return Map.of();
        }
        timeout();
        var keys = new HashMap<String, String>();
        var result = new LinkedHashMap<String, List<Neighbor>>();
        for (var node : nodes) {
            long scope = family == Family.SECTION_LOCAL ? node.epoch() : revision;
            String key = VectorMath.digest("exact-v1:" + gen + ":" + scope + ":" + node.key() + ":"
                    + node.content() + ":" + node.digest() + ":" + family + ":" + k + ":" + settings.threshold);
            var hit = cache.read(key, k);
            if (hit == null) {
                keys.put(node.key(), key);
                result.put(node.key(), new ArrayList<>());
            } else {
                result.put(node.key(), hit);
            }
        }
        if (!keys.isEmpty()) {
            query(gen, revision, family, k, keys, result);
            keys.forEach((source, key) -> cache.put(key, result.get(source)));
        }
        return result;
    }

    private void query(String gen, long revision, Family family, int k, Map<String, String> keys,
            Map<String, List<Neighbor>> result) {
        String query = """
                with candidates as materialized (
                    select p.*, v.embedding from semantic_vector_projection p
                    join semantic_vector_value v using(vector_digest) where
                """ + VectorIndex.ACTIVE + """
                )
                select s.node_key, n.* from candidates s
                cross join lateral (
                    select p.node_key as target, p.vector_digest, 1 - (p.embedding <=> s.embedding) as score
                    from candidates p where p.node_key<>s.node_key and
                """ + family.condition + """
                    order by score desc, p.node_key asc limit :k
                ) n where s.node_key in (:keys) and n.score>=:threshold
                order by s.node_key,n.score desc,n.target
                """;
        sql.query(query, VectorIndex.at(gen, revision).addValue("keys", keys.keySet())
                .addValue("k", k).addValue("threshold", settings.threshold), rs -> {
                    result.get(rs.getString(1)).add(new Neighbor(rs.getString(2), rs.getString(3), rs.getDouble(4)));
                });
    }

    @Transactional(readOnly = true)
    public List<Neighbor> recommend(String gen, long revision, UUID account, double[] interest, List<String> keys) {
        if (keys.isEmpty()) {
            return List.of();
        }
        String vector = Arrays.toString(interest);
        String key = VectorMath.digest("personal-v1:" + gen + ":" + revision + ":" + account + ":"
                + vector + ":" + keys + ":" + settings.recommendK);
        var cached = cache.read(key, settings.recommendK);
        if (cached != null) {
            return cached;
        }
        timeout();
        var result = sql.query("""
                select p.node_key, p.vector_digest, 1 - (v.embedding <=> cast(:vector as vector)) as score
                from semantic_vector_projection p join semantic_vector_value v using(vector_digest) where
                """ + VectorIndex.ACTIVE + """
                and p.node_key in (:keys) and p.section_id is null order by score desc, p.course_id limit :k
                """, VectorIndex.at(gen, revision).addValue("keys", keys).addValue("vector", vector)
                .addValue("k", settings.recommendK), (rs, row) ->
                        new Neighbor(rs.getString(1), rs.getString(2), rs.getDouble(3)));
        cache.put(key, result, account);
        return result;
    }
}
