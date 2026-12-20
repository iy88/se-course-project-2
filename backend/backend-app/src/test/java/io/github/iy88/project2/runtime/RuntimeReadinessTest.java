package io.github.iy88.project2.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RuntimeReadinessTest {

    @Test
    void trafficIsAcceptedOnlyBetweenReadyAndShutdownEvents() {
        var readiness = new RuntimeReadiness();
        assertThat(readiness.acceptingTraffic()).isFalse();
        readiness.applicationReady();
        assertThat(readiness.acceptingTraffic()).isTrue();
        readiness.markStopping();
        assertThat(readiness.acceptingTraffic()).isFalse();
        readiness.markReady();
        assertThat(readiness.acceptingTraffic()).isTrue();
        readiness.contextClosed();
        assertThat(readiness.acceptingTraffic()).isFalse();
    }
}
