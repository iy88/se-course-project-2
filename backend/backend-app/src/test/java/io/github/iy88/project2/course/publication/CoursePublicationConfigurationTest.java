package io.github.iy88.project2.course.publication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class CoursePublicationConfigurationTest {
    @Test
    void assemblesThePublisherWithoutOpeningARabbitConnection() {
        var config = new CoursePublicationConfiguration();
        var environment = environment();
        var settings = config.coursePublicationRuntimeSettings(environment);
        assertThat(config.coursePublicationScheduler().getPoolSize()).isEqualTo(2);
        try (var messaging = config.coursePublicationMessaging(mock(OutboxStore.class),
                mock(RuntimeStateStore.class), settings, environment)) {
            assertThat(messaging).isNotNull();
        }
    }

    @Test
    void missingRequiredRabbitSettingsFailWithTheExistingNames() {
        var config = new CoursePublicationConfiguration();
        assertThatThrownBy(() -> config.coursePublicationMessaging(mock(OutboxStore.class),
                mock(RuntimeStateStore.class), CoursePublicationRuntimeSettings.defaults(),
                environment().withProperty("RABBITMQ_PUBLISHER_PASSWORD", " ")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("RABBITMQ_PUBLISHER_PASSWORD");
    }

    private static MockEnvironment environment() {
        return new MockEnvironment().withProperty("RABBITMQ_HOST", "127.0.0.1")
                .withProperty("RABBITMQ_PORT", "5672").withProperty("RABBITMQ_VHOST", "/synthetic")
                .withProperty("RABBITMQ_PUBLISHER_USERNAME", "synthetic-publisher")
                .withProperty("RABBITMQ_PUBLISHER_PASSWORD", "synthetic-password");
    }
}
