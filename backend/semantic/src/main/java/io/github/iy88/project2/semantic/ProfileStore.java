package io.github.iy88.project2.semantic;

import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort.NodeKey;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
class ProfileStore {
    record Profile(String generation, long revision, List<NodeKey> sources, Instant updated) { }
    record Item(int rank, UUID course, UUID content, String digest, double score, NodeKey reason) { }
    record Publication(String generation, long revision, String digest, double[] ema, Instant lastVisit,
            List<NodeKey> sources, List<Item> items) { }

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    private final PersonalRecommendationCache cache;

    ProfileStore(JdbcTemplate jdbc, JsonMapper json, PersonalRecommendationCache cache) {
        this.cache = cache;
        this.jdbc = jdbc;
        this.json = json;
    }

    UUID upper() {
        return jdbc.query("select account_id from semantic_profile order by account_id desc limit 1",
                (rs, row) -> rs.getObject(1, UUID.class)).stream().findFirst().orElse(null);
    }

    List<UUID> page(UUID upper, UUID after, int size) {
        if (upper == null) {
            return List.of();
        }
        return jdbc.query("""
                select account_id from semantic_profile where account_id<=?
                and (cast(? as uuid) is null or account_id>?) order by account_id limit ?
                """, (rs, row) -> rs.getObject(1, UUID.class), upper, after, after, size);
    }

    void clear(UUID account) {
        jdbc.update("delete from semantic_profile where account_id=?", account);
        String owner = PersonalRecommendationCache.owner(account);
        if (!cache.evict(owner)) {
            jdbc.update("""
                    insert into semantic_cache_eviction(namespace_digest) values (?)
                    on conflict (namespace_digest) do update set requested_at=now()
                    """, owner);
        }
    }

    void publish(UUID account, Publication board) {
        jdbc.update("""
                insert into semantic_profile as old(account_id,model_generation,corpus_revision,profile_revision,
                    source_digest,interest_embedding,last_visit_at,updated_at,sources)
                values (?,?,?,1,?,cast(? as vector),?,now(),cast(? as jsonb))
                on conflict(account_id) do update set model_generation=excluded.model_generation,
                    corpus_revision=excluded.corpus_revision, profile_revision=old.profile_revision+1,
                    source_digest=excluded.source_digest,interest_embedding=excluded.interest_embedding,
                    last_visit_at=excluded.last_visit_at,updated_at=now(),sources=excluded.sources
                """, account, board.generation(), board.revision(), board.digest(), Arrays.toString(board.ema()),
                Timestamp.from(board.lastVisit()), json.writeValueAsString(board.sources()));
        jdbc.update("delete from semantic_recommendation_item where account_id=?", account);
        if (!board.items().isEmpty()) {
            jdbc.batchUpdate("""
                    insert into semantic_recommendation_item(account_id,rank,course_id,content_id,vector_digest,
                        similarity,reason_course_id,reason_content_id,reason_section_id) values (?,?,?,?,?,?,?,?,?)
                    """, board.items().stream().map(i -> new Object[] {account, i.rank(), i.course(), i.content(),
                    i.digest(), i.score(), i.reason().courseId(), i.reason().contentId(), i.reason().sectionId()}).toList());
        }
    }

    Profile read(UUID account) {
        return jdbc.query("""
                select model_generation,corpus_revision,sources,updated_at from semantic_profile where account_id=?
                """, (rs, row) -> new Profile(rs.getString(1), rs.getLong(2),
                Arrays.asList(json.readValue(rs.getString(3), NodeKey[].class)), rs.getTimestamp(4).toInstant()),
                account).stream().findFirst().orElse(null);
    }

    List<Item> items(UUID account) {
        return jdbc.query("""
                select rank,course_id,content_id,vector_digest,similarity,reason_course_id,reason_section_id,
                    reason_content_id from semantic_recommendation_item where account_id=? order by rank
                """, (rs, row) -> new Item(rs.getInt(1), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getString(4), rs.getDouble(5), new NodeKey(rs.getObject(6, UUID.class), rs.getObject(7, UUID.class),
                rs.getObject(8, UUID.class))), account);
    }
}
