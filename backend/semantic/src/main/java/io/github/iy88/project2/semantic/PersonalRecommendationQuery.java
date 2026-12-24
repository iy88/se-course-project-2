package io.github.iy88.project2.semantic;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Exact pgvector search for personal recommendations. */
@Repository
class PersonalRecommendationQuery {
    private final NamedParameterJdbcTemplate sql;
    private final SemanticSettings settings;
    private final PersonalRecommendationCache cache;

    PersonalRecommendationQuery(JdbcTemplate jdbc, SemanticSettings settings, PersonalRecommendationCache cache) {
        sql = new NamedParameterJdbcTemplate(jdbc);
        this.settings = settings;
        this.cache = cache;
    }

    private void timeout() {
        sql.queryForObject("select set_config('statement_timeout',:ms,true)",
                Map.of("ms", String.valueOf(settings.timeoutMs)), String.class);
    }

    @Transactional(readOnly = true)
    public List<Neighbor> recommend(String gen, long revision, UUID account, double[] interest, List<String> keys) {
        if (keys.isEmpty()) {
            return List.of();
        }
        String vector = Arrays.toString(interest);
        String key = VectorMath.digest("personal-v1:" + gen + ":" + revision + ":"
                + vector + ":" + keys + ":" + settings.recommendK);
        var cached = cache.read(account, key);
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
        cache.put(account, key, result);
        return result;
    }
}
