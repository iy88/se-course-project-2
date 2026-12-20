package io.github.iy88.project2.course.publication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class CoursePublicationRuntimeSettingsTest {
    @Test
    void defaultsAndOverridesStayWithinTheBoundedRanges() {
        CoursePublicationRuntimeSettings defaults = CoursePublicationRuntimeSettings.defaults();
        assertThat(defaults.receiptBatch()).isEqualTo(20);
        var environment = new MockEnvironment()
                .withProperty("COURSE_RECEIPT_BATCH", "4");
        var settings = CoursePublicationRuntimeSettings.from(environment);
        assertThat(settings.receiptBatch()).isEqualTo(4);
    }

    @Test
    void rejectsInvalidBoundsAndNonNumericValues() {
        assertThatThrownBy(() -> new CoursePublicationRuntimeSettings(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("COURSE_RECEIPT_BATCH");
        assertThatThrownBy(() -> new CoursePublicationRuntimeSettings(101))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("COURSE_RECEIPT_BATCH");
        assertThatThrownBy(() -> CoursePublicationRuntimeSettings.from(
                new MockEnvironment().withProperty("COURSE_RECEIPT_BATCH", "many")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("COURSE_RECEIPT_BATCH");
    }
}
