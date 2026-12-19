package io.github.iy88.project2.course.publication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class CoursePublicationRuntimeSettingsTest {
    @Test
    void defaultsAndOverridesStayWithinTheBoundedRanges() {
        CoursePublicationRuntimeSettings defaults = CoursePublicationRuntimeSettings.defaults();
        assertThat(defaults.publishBatch()).isEqualTo(10);
        assertThat(defaults.publishConfirmTimeout()).isEqualTo(Duration.ofSeconds(3));
        assertThat(defaults.receiptBatch()).isEqualTo(20);
        var environment = new MockEnvironment()
                .withProperty("COURSE_MQ_PUBLISH_BATCH", "7")
                .withProperty("COURSE_MQ_PUBLISH_CONFIRM_TIMEOUT_MS", "1500")
                .withProperty("COURSE_RECEIPT_BATCH", "4")
                .withProperty("COURSE_RECEIPT_SCAN_INTERVAL_MS", "2500");
        var settings = CoursePublicationRuntimeSettings.from(environment);
        assertThat(settings.publishBatch()).isEqualTo(7);
        assertThat(settings.publishConfirmTimeout()).isEqualTo(Duration.ofMillis(1500));
        assertThat(settings.receiptBatch()).isEqualTo(4);
        assertThat(settings.receiptScanIntervalMs()).isEqualTo(2500);
    }

    @Test
    void rejectsInvalidBoundsAndNonNumericValues() {
        assertThatThrownBy(() -> new CoursePublicationRuntimeSettings(0, 3_000, 1_000, 20, 1_000))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CoursePublicationRuntimeSettings(10, 60_001, 1_000, 20, 1_000))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CoursePublicationRuntimeSettings.from(
                new MockEnvironment().withProperty("COURSE_RECEIPT_BATCH", "many")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("COURSE_RECEIPT_BATCH");
    }
}
