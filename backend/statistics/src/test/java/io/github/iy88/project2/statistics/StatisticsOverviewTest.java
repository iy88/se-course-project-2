package io.github.iy88.project2.statistics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class StatisticsOverviewTest {
    private final LearningStatistics learning = mock(LearningStatistics.class);
    private final StatisticsOverview overview = new StatisticsOverview(learning);

    @Test
    void defaultsToSevenDays() {
        when(learning.overview(any(), any())).thenReturn(emptyOverview());

        overview.read(null);

        assertThat(capturedWindow()).isCloseTo(Duration.ofDays(7), Duration.ofMinutes(1));
    }

    @Test
    void supportsThirtyDayWindow() {
        when(learning.overview(any(), any())).thenReturn(emptyOverview());

        overview.read("30d");

        assertThat(capturedWindow()).isCloseTo(Duration.ofDays(30), Duration.ofMinutes(1));
    }

    @Test
    void supportsRollingHours() {
        when(learning.overview(any(), any())).thenReturn(emptyOverview());
        overview.read("24h");
        assertThat(capturedWindow()).isEqualTo(Duration.ofHours(24));
    }

    @Test
    void rejectsUnknownPeriod() {
        assertThatThrownBy(() -> overview.read("1y"))
                .isInstanceOfSatisfying(LearningFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo("INVALID_REQUEST"));
    }

    private Duration capturedWindow() {
        var from = ArgumentCaptor.forClass(Instant.class);
        var to = ArgumentCaptor.forClass(Instant.class);
        verify(learning).overview(from.capture(), to.capture());
        return Duration.between(from.getValue(), to.getValue());
    }

    private static LearningViews.LearningOverview emptyOverview() {
        Instant now = Instant.now();
        return new LearningViews.LearningOverview(0, 0, 0, 0, 0, now, now, now, List.of());
    }
}
