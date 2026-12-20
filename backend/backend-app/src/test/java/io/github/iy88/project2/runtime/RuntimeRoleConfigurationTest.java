package io.github.iy88.project2.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import javax.sql.DataSource;
import io.github.iy88.project2.core.async.outbox.OutboxOwnership;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;

class RuntimeRoleConfigurationTest {
    private final ApplicationContextRunner roleRunner = new ApplicationContextRunner()
            .withUserConfiguration(RuntimeRoleConfiguration.class);

    @Test
    void rejectsMissingRole() {
        roleRunner.run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("APP_ROLE");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"API", "admin", "api "})
    void rejectsInvalidRole(String role) {
        roleRunner.withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
                new org.springframework.core.env.MapPropertySource("role", java.util.Map.of("APP_ROLE", role))))
                .run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("APP_ROLE");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"api", "worker", "scheduler"})
    void acceptsStrictRole(String role) {
        roleRunner.withPropertyValues("APP_ROLE=" + role)
                .run(context -> assertThat(context.getBean(AppRole.class).value()).isEqualTo(role));
    }

    @ParameterizedTest
    @ValueSource(strings = {"api", "worker"})
    void schedulingIsAbsentOutsideSchedulerRole(String role) {
        new ApplicationContextRunner()
                .withUserConfiguration(SchedulerRoleConfiguration.class)
                .withPropertyValues("APP_ROLE=" + role)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(SchedulerLock.class);
                    assertThat(context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class)).isEmpty();
                });
    }

    @Test
    void schedulerRoleEnablesSchedulingAndAcquiresExclusiveLock() {
        new ApplicationContextRunner()
                .withUserConfiguration(SchedulerRoleConfiguration.class)
                .withPropertyValues("APP_ROLE=scheduler", "SCHEDULER_LOCK_CHECK_INTERVAL_MS=3600000")
                .withBean(DataSource.class, RuntimeRoleConfigurationTest::lockableDataSource)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(SchedulerLock.class);
                    assertThat(context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class)).hasSize(1);
                });
    }

    @Test
    void schedulerLockIsTheSingleOutboxOwnershipBean() {
        new ApplicationContextRunner()
                .withUserConfiguration(RuntimeRoleConfiguration.class, SchedulerRoleConfiguration.class)
                .withPropertyValues("APP_ROLE=scheduler", "SCHEDULER_LOCK_CHECK_INTERVAL_MS=3600000")
                .withBean(DataSource.class, RuntimeRoleConfigurationTest::lockableDataSource)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(OutboxOwnership.class);
                    assertThat(context.getBean(OutboxOwnership.class)).isSameAs(context.getBean(SchedulerLock.class));
                });
    }

    private static DataSource lockableDataSource() {
        try {
            DataSource dataSource = mock(DataSource.class);
            Connection connection = mock(Connection.class);
            PreparedStatement statement = mock(PreparedStatement.class);
            ResultSet result = mock(ResultSet.class);
            when(dataSource.getConnection()).thenReturn(connection);
            when(connection.prepareStatement(anyString())).thenReturn(statement);
            when(statement.executeQuery()).thenReturn(result);
            when(result.next()).thenReturn(true);
            when(result.getBoolean(1)).thenReturn(true);
            return dataSource;
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }
}
