package io.github.iy88.project2.semantic;

import io.github.iy88.project2.contracts.semantic.SemanticSourcePort;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Bounded mark and sweep. No HTTP path participates in reclamation. */
@Service
public class SemanticRetention {
    private final NamedParameterJdbcTemplate sql;
    private final SemanticSettings settings;
    private final SemanticSourcePort source;
    private final PersonalRecommendationCache cache;

    SemanticRetention(JdbcTemplate jdbc, SemanticSettings settings, SemanticSourcePort source,
            PersonalRecommendationCache cache) {
        this.sql = new NamedParameterJdbcTemplate(jdbc);
        this.settings = settings;
        this.source = source;
        this.cache = cache;
    }

    public void retryEvictions() {
        var requests = sql.query("""
                select namespace_digest, requested_at from semantic_cache_eviction order by requested_at limit 8
                """, (rs, i) -> Map.of("owner", rs.getString(1), "at", rs.getTimestamp(2)));
        for (var request : requests) {
            if (!cache.evict((String) request.get("owner"))) {
                return;
            }
            sql.update("delete from semantic_cache_eviction where namespace_digest=:owner and requested_at=:at",
                    request);
        }
    }

    @Transactional(timeout = 10)
    public void prune() {
        String current = source.currentGeneration();
        if (current == null) {
            return;
        }
        var args = Map.<String, Object>of("gen", current, "limit", settings.batch, "days", settings.retentionDays);
        sql.queryForObject("select set_config('statement_timeout','3000',true)", args, String.class);
        retireFencedScopes(args);
        retireGenerations(args);
        markTerminal(args);
        sweepMappings(args);
        sweepResults(args);
    }

    private void retireFencedScopes(Map<String, Object> args) {
        sql.update("""
                with stale as (
                  select s.task_type, s.scope_key, s.active_batch_id, s.pending_batch_id
                  from semantic_compute_state s join async_runtime_state r on r.singleton
                  where r.gate_state='OPEN' and s.recovery_epoch<>r.recovery_epoch
                    and (s.active_batch_id is not null or s.pending_batch_id is not null)
                  limit :limit for update of s skip locked
                ), discarded as (
                  update semantic_compute_batch b set compute_batch_status='DISCARDED', checkpoint=null,
                    last_error_code='RECOVERY_EPOCH_CHANGED'
                  from stale s where b.batch_id in (s.active_batch_id,s.pending_batch_id)
                )
                update semantic_compute_state s set active_batch_id=null, pending_batch_id=null,
                  pending_recovery_scan=false,pending_from_revision=null,pending_to_revision=null,pending_first_dirty_at=null,
                  pending_last_dirty_at=null,pending_due_at=null,pending_hard_due_at=null
                from stale old where s.task_type=old.task_type and s.scope_key=old.scope_key
                """, args);
    }

    private void retireGenerations(Map<String, Object> args) {
        sql.update("update semantic_corpus set inactive_since=null where model_generation=:gen and inactive_since is not null", args);
        // A generation switch alone is insufficient: wait for a successful replacement graph.
        sql.update("""
                update semantic_corpus set inactive_since=now() where model_generation in (
                  select model_generation from semantic_corpus where model_generation<>:gen and inactive_since is null
                  and exists (select 1 from semantic_corpus where model_generation=:gen and network_projection_id is not null)
                  limit :limit for update skip locked)
                """, args);
        sql.update("""
                update semantic_corpus set network_projection_id=null, network_revision=null, computed_at=null
                where model_generation in (
                  select c.model_generation from semantic_corpus c where c.model_generation<>:gen
                  and c.inactive_since < now()-make_interval(days=>:days) and c.network_projection_id is not null
                  and exists (select 1 from semantic_corpus where model_generation=:gen and network_projection_id is not null)
                  and not exists (select 1 from semantic_compute_batch b where b.corpus_generation=c.model_generation
                    and b.compute_batch_status in ('RUNNING','READY','RETRY_WAIT'))
                  limit :limit for update skip locked)
                """, args);
    }

    private void markTerminal(Map<String, Object> args) {
        sql.update("""
                update semantic_compute_batch set retired_at=now() where batch_id in (
                  select b.batch_id from semantic_compute_batch b
                  where b.compute_batch_status in ('SUCCEEDED','DISCARDED','FAILED') and b.retired_at is null
                  and not exists (select 1 from semantic_corpus c where c.network_projection_id=b.batch_id)
                  and not exists (select 1 from semantic_compute_state s where s.task_type=b.task_type
                    and s.scope_key=b.scope_key and (b.batch_id in (s.active_batch_id,s.pending_batch_id)
                      or (b.compute_batch_status='FAILED' and s.recovery_epoch=b.recovery_epoch
                        and b.captured_to_revision>s.processed_revision)))
                  limit :limit for update skip locked)
                """, args);
    }

    private void sweepMappings(Map<String, Object> args) {
        // A PERSONAL checkpoint may be newer than the dispatch target. Protect both revisions.
        sql.update("""
                with pins as (
                  select model_generation as gen,network_revision as rev from semantic_corpus
                  union all select desired_corpus_generation,desired_corpus_revision from semantic_compute_state
                    where pending_batch_id is not null
                  union all select corpus_generation,corpus_revision from semantic_compute_batch
                    where compute_batch_status in ('RUNNING','READY','RETRY_WAIT')
                  union all select checkpoint->>'gen',cast(checkpoint->>'revision' as bigint)
                    from semantic_compute_batch where task_type='PERSONAL' and checkpoint is not null
                )
                delete from semantic_vector_projection where ctid in (
                  select p.ctid from semantic_vector_projection p join semantic_corpus c using(model_generation)
                  where (p.retired_at < now()-make_interval(days=>:days) or
                    (c.model_generation<>:gen and c.inactive_since < now()-make_interval(days=>:days)
                      and c.network_projection_id is null))
                  and not exists (select 1 from pins where gen=p.model_generation and rev>=p.valid_from
                    and (p.valid_until is null or rev<p.valid_until))
                  limit :limit for update of p skip locked)
                """, args);
        sql.update("""
                delete from semantic_vector_value where vector_digest in (
                  select v.vector_digest from semantic_vector_value v where v.created_at < now()-make_interval(days=>:days)
                  and not exists (select 1 from semantic_vector_projection p where p.vector_digest=v.vector_digest)
                  and not exists (select 1 from semantic_recommendation_item i where i.vector_digest=v.vector_digest)
                  limit :limit for update skip locked)
                """, args);
    }

    private void sweepResults(Map<String, Object> args) {
        sql.update("""
                delete from semantic_network_neighbor where ctid in (
                  select n.ctid from semantic_network_neighbor n left join semantic_compute_batch b
                    on n.network_projection_id=b.batch_id
                  where (b.retired_at < now()-make_interval(days=>:days)
                    or (b.batch_id is null and n.created_at < now()-make_interval(days=>:days)))
                  and not exists (select 1 from semantic_corpus c where c.network_projection_id=n.network_projection_id)
                  limit :limit for update of n skip locked)
                """, args);
        sql.update("""
                delete from semantic_recommend_dispatch_receipt where ctid in (
                  select r.ctid from semantic_recommend_dispatch_receipt r join semantic_compute_batch b using(batch_id)
                  where b.retired_at < now()-make_interval(days=>:days) limit :limit for update of r skip locked)
                """, args);
        sql.update("""
                delete from semantic_compute_batch where batch_id in (
                  select b.batch_id from semantic_compute_batch b where b.retired_at < now()-make_interval(days=>:days)
                  and not exists (select 1 from semantic_recommend_dispatch_receipt r where r.batch_id=b.batch_id)
                  and not exists (select 1 from semantic_network_neighbor n where n.network_projection_id=b.batch_id)
                  and not exists (select 1 from semantic_corpus c where c.network_projection_id=b.batch_id)
                  limit :limit for update skip locked)
                """, args);
    }
}
