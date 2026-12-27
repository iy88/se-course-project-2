package loadtest.replay;

import io.github.iy88.project2.contracts.course.ModelUsagePort.Operation;
import io.github.iy88.project2.contracts.course.ModelUsagePort.Purpose;
import io.github.iy88.project2.model.ModelProviderLimiter;
import io.github.iy88.project2.model.ModelProviderLimiter.Denied;
import io.github.iy88.project2.model.ModelProviderLimiter.Permit;
import io.github.iy88.project2.model.ModelProviderLimiter.PermitRequest;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public final class ReplayModelStudyTest {
    private ReplayModelStudyTest() {
    }

    public static void main(String[] args) {
        var generation = new Stub();
        var rerank = new Stub();
        var limiter = new ReplayModelStudy.SplitLimiter(generation, rerank);
        var answer = (Permit) limiter.acquireWhenReady(request(Purpose.QA_GENERATION));
        var title = (Permit) limiter.acquire(request(Purpose.QA_TITLE));
        var ranking = (Permit) limiter.acquireWhenReady(request(Purpose.QA_RERANK));
        assert generation.queued == 1 && generation.direct == 1;
        assert rerank.queued == 1 && rerank.direct == 0;
        assert limiter.verify(ranking, Instant.EPOCH) && limiter.renew(ranking);
        assert rerank.verified == ranking && rerank.renewed == ranking;
        limiter.release(ranking, 15L, true);
        assert ranking.permitRef().equals(rerank.released) && rerank.tokens == 15L && rerank.throttled;
        limiter.release(answer, 300L, false);
        assert answer.permitRef().equals(generation.released) && generation.tokens == 300L && !generation.throttled;
        limiter.release(title);
        assert title.permitRef().equals(generation.released) && generation.tokens == null;
        var byId = (Permit) limiter.acquire(request(Purpose.QA_RERANK));
        limiter.release(byId.permitRef());
        assert byId.permitRef().equals(rerank.released);
        rerank.deny = true;
        assert limiter.acquireWhenReady(request(Purpose.QA_RERANK)) instanceof Denied;
        assert generation.queued == 1 && rerank.queued == 2;
        // A recovered permit from another worker still includes the original Redis group.
        var recovered = new ReplayModelStudy.SplitLimiter(generation, rerank);
        recovered.release(ranking);
        assert ranking.permitRef().equals(generation.released);
        var totals = ReplayModelStudy.combine(Map.of("tokens.difference", -4L, "QA_TITLE.granted", 2L),
                Map.of("tokens.difference", 3L, "QA_RERANK.granted", 8L));
        assert totals.equals(Map.of("tokens.difference", -1L, "QA_TITLE.granted", 2L, "QA_RERANK.granted", 8L));
        var metrics = new ReplayStudyMetrics();
        for (int i = 1; i <= 100; i++) {
            metrics.recordConnectionAcquiredNanos(i * 1000L);
        }
        metrics.recordConnectionTimeout();
        assert metrics.poolSummary().equals(Map.of("count", 100L, "timeouts", 1L,
                "p95_us", 95L, "p99_us", 99L, "max_us", 100L));
        System.out.println("Replay model study tests passed");
    }

    private static PermitRequest request(Purpose purpose) {
        var operation = purpose == Purpose.QA_RERANK ? Operation.RERANK : Operation.GENERATION;
        return new PermitRequest(UUID.randomUUID(), "test", "replay", operation.name(),
                operation, purpose, 50, Instant.EPOCH.plusSeconds(10));
    }

    private static final class Stub implements ModelProviderLimiter {
        private int queued;
        private int direct;
        private boolean deny;
        private Permit verified;
        private Permit renewed;
        private String released;
        private Long tokens;
        private boolean throttled;

        @Override
        public Decision acquire(PermitRequest request) {
            direct++;
            return decide(request);
        }

        @Override
        public Decision acquireWhenReady(PermitRequest request) {
            queued++;
            return decide(request);
        }

        private Decision decide(PermitRequest request) {
            return deny ? new Denied(DenialReason.PACING, Instant.EPOCH)
                    : Permit.of(request.callId(), request.model(), Instant.EPOCH, request.deadline(), request.deadline());
        }

        @Override
        public boolean verify(Permit permit, Instant now) {
            verified = permit;
            return true;
        }

        @Override
        public boolean renew(Permit permit) {
            renewed = permit;
            return true;
        }

        @Override
        public void release(String permitRef) {
            released = permitRef;
        }

        @Override
        public void release(Permit permit) {
            release(permit, null, false);
        }

        @Override
        public void release(Permit permit, Long actualTokens, boolean throttled) {
            released = permit.permitRef();
            tokens = actualTokens;
            this.throttled = throttled;
        }
    }
}
