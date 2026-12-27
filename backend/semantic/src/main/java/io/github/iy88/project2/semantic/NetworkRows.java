package io.github.iy88.project2.semantic;

import io.github.iy88.project2.semantic.SemanticViews.Edge;
import io.github.iy88.project2.semantic.SemanticViews.Scope;
import io.github.iy88.project2.core.cache.ProjectionCache;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Only identities, persisted edges and their ranks. No access to embedding values. */
@Repository
class NetworkRows {
    private final ProjectionCache cache;
    private final NamedParameterJdbcTemplate sql;

    NetworkRows(JdbcTemplate jdbc) {
        this(jdbc, Optional.empty());
    }

    @Autowired
    NetworkRows(JdbcTemplate jdbc, Optional<ProjectionCache> cache) {
        this.cache = cache.orElse(ProjectionCache.DIRECT);
        sql = new NamedParameterJdbcTemplate(jdbc);
    }

    List<VectorNode> byKeys(Corpus head, List<String> keys) {
        if (keys.isEmpty()) {
            return List.of();
        }
        return sql.query("select p.* from semantic_vector_projection p where " + VectorIndex.ACTIVE
                + " and p.node_key in (:keys) order by p.node_key", VectorIndex.at(head.modelGeneration,
                head.networkRevision).addValue("keys", keys), VectorIndex::node);
    }

    // Rank the fixed snapshot before doing the live entitlement check. The cursor
    // references only a previously visible key, never an offset or hidden count.
    List<VectorNode> page(Corpus head, Scope scope, String after, int size) {
        if (after != null && !after.isEmpty()) {
            return readPage(head, scope, after, size);
        }
        // Only the fixed first ranking page is shared. NetworkReader still resolves each node
        // against this viewer's currently visible course version before emitting nodes or edges.
        String family = "network-first:" + head.networkRevision + ":" + scope.course() + ":" + scope.section()
                + ":" + scope.cross() + ":" + scope.focusCourse() + ":" + size;
        return cache.list(family, head.networkProjectionId, VectorNode.class,
                () -> readPage(head, scope, "", size));
    }

    private List<VectorNode> readPage(Corpus head, Scope scope, String after, int size) {
        boolean global = scope.course() == null;
        UUID root = global ? scope.focusCourse() : scope.course();
        String focus = root == null ? "" : VectorNode.key(root, scope.section());
        String anchor = root == null ? "" : VectorNode.key(root, null);
        String neighborhood = global || scope.section() != null ? "src.node_key=:focus"
                : "src.course_id=:course and src.section_id is not null";
        String filter = global ? "p.section_id is null"
                : "(p.course_id=:course or (:cross and p.section_id is not null and n.target is not null))";
        String query = """
                with active as materialized (select p.* from semantic_vector_projection p where
                """ + VectorIndex.ACTIVE + """
                ), adjacent as (
                    select case when e.source_node_key=src.node_key then e.target_node_key
                        else e.source_node_key end as target, e.similarity
                    from active src join semantic_network_neighbor e on
                        (e.source_node_key=src.node_key or e.target_node_key=src.node_key)
                    where e.network_projection_id=:projection and (
                """ + neighborhood + """
                    )
                ), neighbors as (select target, max(similarity) as score from adjacent group by target),
                ordered as (
                    select p.*, row_number() over (order by
                        case when p.node_key=:focus then 0 when p.node_key=:anchor then 1
                             when n.target is not null then 2 else 3 end,
                        n.score desc nulls last, p.node_key) as position
                    from active p left join neighbors n on n.target=p.node_key where
                """ + filter + """
                )
                select * from ordered where position > coalesce((select position from ordered where node_key=:after),0)
                order by position limit :size
                """;
        return sql.query(query, VectorIndex.at(head.modelGeneration, head.networkRevision)
                .addValue("projection", head.networkProjectionId).addValue("focus", focus)
                .addValue("anchor", anchor).addValue("course", root).addValue("cross", scope.cross())
                .addValue("after", after).addValue("size", size), VectorIndex::node);
    }

    List<Edge> edges(UUID projection, Collection<String> keys, int limit) {
        if (keys.isEmpty()) {
            return List.of();
        }
        return sql.query("""
                select least(source_node_key,target_node_key) as a,
                       greatest(source_node_key,target_node_key) as b, neighbor_family,max(similarity) as score
                from semantic_network_neighbor where network_projection_id=:projection
                    and source_node_key in (:keys) and target_node_key in (:keys)
                group by 1,2,3 order by score desc,a,b limit :size
                """, Map.of("keys", keys, "projection", projection, "size", limit),
                (rs, row) -> new Edge(rs.getString(1), rs.getString(2),
                        rs.getString(3) + "_SIMILARITY", rs.getDouble(4)));
    }
}
