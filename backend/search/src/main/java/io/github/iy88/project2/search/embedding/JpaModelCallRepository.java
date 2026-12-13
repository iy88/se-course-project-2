package io.github.iy88.project2.search.embedding;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import jakarta.persistence.EntityManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;

/** JPA owns normal model-call persistence; only ordering and the one-time insert are explicit. */
public class JpaModelCallRepository implements ModelCallRepository {
    private final EntityManager entities;

    public JpaModelCallRepository(EntityManager entities) {
        this.entities = entities;
    }

    @Override
    @Transactional
    public void prepare(ModelCall call) {
        entities.persist(ModelCallEntity.prepared(call));
        // Flush makes a duplicate one-time call ID fail before the transport is contacted.
        entities.flush();
    }

    @Override
    @Transactional
    public void finish(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
            Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
            String errorCode) {
        entities.createQuery("""
                UPDATE ModelCallEntity call
                SET call.outcome = :outcome, call.latencyMs = :latency, call.dimensions = :dimensions,
                    call.tokensIn = :tokensIn, call.tokensOut = :tokensOut, call.totalTokens = :totalTokens,
                    call.providerRequestId = :requestId, call.errorCode = :errorCode
                WHERE call.callId = :callId AND call.outcome = :prepared
                """).setParameter("outcome", outcome).setParameter("latency", latencyMs)
                .setParameter("dimensions", dimensions).setParameter("tokensIn", tokensIn)
                .setParameter("tokensOut", tokensOut).setParameter("totalTokens", totalTokens)
                .setParameter("requestId", providerRequestId).setParameter("errorCode", errorCode)
                .setParameter("callId", callId).setParameter("prepared", ModelUsagePort.Outcome.PREPARED)
                .executeUpdate();
    }

    @Override
    @Transactional
    public void notSent(UUID callId, Long latencyMs, String errorCode) {
        entities.createQuery("""
                UPDATE ModelCallEntity call
                SET call.latencyMs = :latency, call.errorCode = :errorCode
                WHERE call.callId = :callId AND call.outcome = :prepared
                """).setParameter("latency", latencyMs).setParameter("errorCode", errorCode)
                .setParameter("callId", callId).setParameter("prepared", ModelUsagePort.Outcome.PREPARED)
                .executeUpdate();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ModelCall> find(ModelUsagePort.Filter filter, Position cursor, int limit) {
        var query = entities.createQuery(select(filter) + order(cursor), ModelCallEntity.class);
        bind(query, filter, cursor);
        return query.setMaxResults(limit).getResultList().stream().map(ModelCallEntity::toCall).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ModelCall> all(ModelUsagePort.Filter filter) {
        var query = entities.createQuery(select(filter) + order(null), ModelCallEntity.class);
        bind(query, filter, null);
        return query.getResultList().stream().map(ModelCallEntity::toCall).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public long count(ModelUsagePort.Filter filter) {
        StringBuilder jpql = new StringBuilder("SELECT count(call) FROM ModelCallEntity call WHERE "
                + "call.startedAt >= :from AND call.startedAt < :to");
        appendFilters(jpql, filter);
        var query = entities.createQuery(jpql.toString(), Long.class);
        bind(query, filter, null);
        return query.getSingleResult();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ModelCall> lastSentCall(String requestKey) {
        return entities.createQuery("""
                SELECT call FROM ModelCallEntity call
                WHERE call.requestKey = :requestKey AND call.outcome <> :prepared
                ORDER BY call.startedAt DESC, call.callId DESC
                """, ModelCallEntity.class).setParameter("requestKey", requestKey)
                .setParameter("prepared", ModelUsagePort.Outcome.PREPARED).setMaxResults(1).getResultList()
                .stream().findFirst().map(ModelCallEntity::toCall);
    }

    @Override
    @Transactional(readOnly = true)
    public Instant asOf() {
        Object value = entities.createQuery("SELECT CURRENT_TIMESTAMP").getSingleResult();
        return value instanceof Instant instant ? instant
                : value instanceof Timestamp timestamp ? timestamp.toInstant() : Instant.now();
    }

    private static String select(ModelUsagePort.Filter filter) {
        StringBuilder jpql = new StringBuilder("SELECT call FROM ModelCallEntity call WHERE "
                + "call.startedAt >= :from AND call.startedAt < :to");
        appendFilters(jpql, filter);
        return jpql.toString();
    }

    private static void appendFilters(StringBuilder jpql, ModelUsagePort.Filter filter) {
        if (filter.model() != null && !filter.model().isBlank()) {
            jpql.append(" AND call.model = :model");
        }
        if (filter.purpose() != null) {
            jpql.append(" AND call.purpose = :purpose");
        }
        if (filter.outcome() != null) {
            jpql.append(" AND call.outcome = :outcome");
        }
    }

    private static String order(Position cursor) {
        return cursor == null
                ? " ORDER BY call.startedAt DESC, call.callId DESC"
                : " AND (call.startedAt < :cursorTime OR (call.startedAt = :cursorTime AND call.callId < :cursorId))"
                        + " ORDER BY call.startedAt DESC, call.callId DESC";
    }

    private static void bind(jakarta.persistence.TypedQuery<?> query, ModelUsagePort.Filter filter,
            Position cursor) {
        query.setParameter("from", filter.from()).setParameter("to", filter.to());
        if (filter.model() != null && !filter.model().isBlank()) {
            query.setParameter("model", filter.model());
        }
        if (filter.purpose() != null) {
            query.setParameter("purpose", filter.purpose());
        }
        if (filter.outcome() != null) {
            query.setParameter("outcome", filter.outcome());
        }
        if (cursor != null) {
            query.setParameter("cursorTime", cursor.startedAt()).setParameter("cursorId", cursor.callId());
        }
    }
}
