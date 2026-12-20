package io.github.iy88.project2.course.publication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.course.CoursePublicationService;
import io.github.iy88.project2.course.CourseReceiptRecovery;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;

class CoursePublicationConfigurationTest {
    @Test
    void assemblesOnlyReceiptRecoveryWithoutOpeningARabbitConnection() {
        var config = new CoursePublicationConfiguration();
        var settings = config.coursePublicationRuntimeSettings(new MockEnvironment());
        assertThat(settings.receiptBatch()).isEqualTo(40);
        assertThat(config.courseReceiptRecovery(mock(CoursePublicationService.class), settings)).isNotNull();
    }

    @Test
    void createsReceiptRecoveryOnlyForTheWorkerRole() {
        var runner = new ApplicationContextRunner()
                .withUserConfiguration(CoursePublicationConfiguration.class)
                .withBean(CoursePublicationService.class, () -> mock(CoursePublicationService.class));
        runner.withPropertyValues("APP_ROLE=worker")
                .run(context -> assertThat(context).hasSingleBean(CourseReceiptRecovery.class));
        runner.withPropertyValues("APP_ROLE=api")
                .run(context -> assertThat(context).doesNotHaveBean(CourseReceiptRecovery.class));
        runner.withPropertyValues("APP_ROLE=scheduler")
                .run(context -> assertThat(context).doesNotHaveBean(CourseReceiptRecovery.class));
    }
}
