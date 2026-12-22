package io.github.iy88.project2.contracts.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelTaskStatusContractTest {
    @Test
    void taskStatusProjectionCarriesAggregateCountsAndOptionalRetryMetadata() {
        UUID taskId = UUID.randomUUID();
        Instant retryAt = Instant.parse("2026-12-19T00:00:00Z");
        ModelTaskStatus status = new ModelTaskStatus(taskId, "RETRY_WAIT", 4, 2, 1, 1, retryAt, null, 1L);
        assertThat(status.taskId()).isEqualTo(taskId);
        assertThat(status.state()).isEqualTo("RETRY_WAIT");
        assertThat(status.total()).isEqualTo(4);
        assertThat(status.succeeded()).isEqualTo(2);
        assertThat(status.failed()).isEqualTo(1);
        assertThat(status.remaining()).isEqualTo(1);
        assertThat(status.nextRetryAt()).isEqualTo(retryAt);
        assertThat(status.failureCode()).isNull();
        assertThat(status.executionEpoch()).isEqualTo(1L);
        assertThatThrownBy(() -> new ModelTaskStatus(taskId, "RUNNING", 1, 2, 0, 0, null, null, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ModelTaskStatus(taskId, "RUNNING", 2, 0, 0, 1, null, null, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ModelTaskStatus(null, "QUEUED", 0, 0, 0, 0, null, null, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
