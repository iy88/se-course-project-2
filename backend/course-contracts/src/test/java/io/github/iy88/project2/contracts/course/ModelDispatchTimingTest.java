package io.github.iy88.project2.contracts.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.ModelDispatchTiming.Outcome;
import io.github.iy88.project2.contracts.course.ModelDispatchTiming.Stage;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class ModelDispatchTimingTest {
    @Test
    void countsCompletedMeasurementsOnceAndOmitsUnreachedStages() {
        var timing = new ModelDispatchTiming(ModelUsagePort.Purpose.QA_RERANK, Instant.EPOCH,
                Instant.EPOCH.plusMillis(4));
        assertThat(timing.measure(Stage.AUTHORIZATION, () -> 42)).isEqualTo(42);
        assertThatThrownBy(() -> timing.recheck(() -> {
            throw new IllegalStateException("denied");
        })).isInstanceOf(IllegalStateException.class);
        timing.finish(Outcome.EXPIRED);
        timing.finish(Outcome.CONFIRMED);
        var stats = ModelDispatchTiming.snapshot();
        assertThat(stats).containsKeys("QA_RERANK.EXPIRED.AUTHORIZATION", "QA_RERANK.EXPIRED.EVIDENCE")
                .doesNotContainKeys("QA_RERANK.CONFIRMED.TOTAL", "QA_RERANK.EXPIRED.CONFIRM");
        var total = stats.get("QA_RERANK.EXPIRED.TOTAL");
        assertThat(total.count()).isOne();
        assertThat(total.p50()).isGreaterThanOrEqualTo(4000);
        assertThat(total.p95()).isEqualTo(total.p99()).isEqualTo(total.max());
    }

    @Test
    void boundedSampleReportsHowManyOlderCallsWereDiscarded() {
        for (int i = 0; i < 4100; i++) {
            new ModelDispatchTiming(ModelUsagePort.Purpose.QA_TITLE, Instant.EPOCH, Instant.EPOCH.plusMillis(i))
                    .finish(Outcome.CONFIRMED);
        }
        var data = ModelDispatchTiming.snapshot().get("QA_TITLE.CONFIRMED.GRANT_RECEIPT");
        assertThat(data.count()).isEqualTo(4100);
        assertThat(data.samples()).hasSize(4096);
        assertThat(data.samples()[0]).isEqualTo(4000);
        assertThat(data.p50()).isEqualTo(2051000);
        assertThat(data.p95()).isLessThan(data.p99());
        assertThat(data.max()).isEqualTo(4099000);
    }
}
