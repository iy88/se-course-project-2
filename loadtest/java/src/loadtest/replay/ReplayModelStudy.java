package loadtest.replay;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.model.ModelProviderLimiter;
import io.github.iy88.project2.qa.execution.RedisModelProviderLimiter;
import io.lettuce.core.api.StatefulRedisConnection;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;

/** Separate replay-only rerank limits. The normal worker bootstraps both model keys exactly once. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
public class ReplayModelStudy {
    @Bean
    @Primary
    ModelProviderLimiter studyLimiter(@Qualifier("modelProviderLimiter") ModelProviderLimiter original,
            StatefulRedisConnection<String, String> redis, Environment env) {
        if (env.getRequiredProperty("DASHSCOPE_GENERAL_MODEL")
                .equals(env.getRequiredProperty("DASHSCOPE_RERANKER_MODEL"))) {
            throw new IllegalStateException("Independent replay limits require separate model groups");
        }
        var rerank = new RedisModelProviderLimiter(redis.sync(), env.getRequiredProperty("REDIS_NAMESPACE"),
                env.getRequiredProperty("MODEL_QUOTA_GROUP"),
                env.getRequiredProperty("LOADTEST_RERANK_REQUESTS_PER_MINUTE", Integer.class),
                env.getRequiredProperty("LOADTEST_RERANK_TOKENS_PER_MINUTE", Long.class),
                env.getRequiredProperty("LOADTEST_RERANK_MAX_INFLIGHT", Integer.class),
                env.getProperty("MODEL_EXECUTION_LEASE_MS", Long.class, 60000L));
        return new SplitLimiter(original, rerank);
    }

    public static Map<String, Long> counters(ModelProviderLimiter limiter) {
        if (limiter instanceof SplitLimiter split) {
            return combine(counters(split.generation), counters(split.rerank));
        }
        return ((RedisModelProviderLimiter) limiter).admissionCounters();
    }

    static Map<String, Long> combine(Map<String, Long> generation, Map<String, Long> rerank) {
        var totals = new HashMap<>(generation);
        rerank.forEach((key, count) -> totals.merge(key, count, Long::sum));
        return Map.copyOf(totals);
    }

    static final class SplitLimiter implements ModelProviderLimiter {
        private final ModelProviderLimiter generation;
        private final ModelProviderLimiter rerank;
        private final Set<String> rerankPermits = ConcurrentHashMap.newKeySet();

        SplitLimiter(ModelProviderLimiter generation, ModelProviderLimiter rerank) {
            this.generation = generation;
            this.rerank = rerank;
        }

        @Override
        public Decision acquire(PermitRequest request) {
            return acquire(request, false);
        }

        @Override
        public Decision acquireWhenReady(PermitRequest request) {
            return acquire(request, true);
        }

        private Decision acquire(PermitRequest request, boolean queued) {
            boolean ranking = request.operation() == ModelUsagePort.Operation.RERANK;
            var owner = ranking ? rerank : generation;
            Decision result = queued ? owner.acquireWhenReady(request) : owner.acquire(request);
            if (ranking && result instanceof Permit permit) {
                rerankPermits.add(permit.permitRef());
            }
            return result;
        }

        @Override
        public boolean verify(Permit permit, Instant now) {
            return owner(permit).verify(permit, now);
        }

        @Override
        public boolean renew(Permit permit) {
            return owner(permit).renew(permit);
        }

        private ModelProviderLimiter owner(Permit permit) {
            return permit != null && rerankPermits.contains(permit.permitRef()) ? rerank : generation;
        }

        @Override
        public void release(String permitRef) {
            if (permitRef != null && rerankPermits.remove(permitRef)) {
                rerank.release(permitRef);
            } else {
                generation.release(permitRef);
            }
        }

        @Override
        public void release(Permit permit) {
            release(permit, null, false);
        }

        @Override
        public void release(Permit permit, Long actualTokens, boolean throttled) {
            // After a restart the persisted permit still carries its routed Redis quota group.
            if (permit != null && rerankPermits.remove(permit.permitRef())) {
                rerank.release(permit, actualTokens, throttled);
            } else {
                generation.release(permit, actualTokens, throttled);
            }
        }
    }
}
