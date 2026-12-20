package io.github.iy88.project2.runtime.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxOwnership;
import io.github.iy88.project2.account.enrollment.PendingAdminInvitations;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.runtime.QaActivityRuntimeConfiguration;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class SchedulerOutboxConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(SchedulerOutboxConfiguration.class)
            .withBean(OutboxStore.class, () -> mock(OutboxStore.class))
            .withBean(RuntimeStateStore.class, () -> mock(RuntimeStateStore.class))
            .withBean(PendingAdminInvitations.class, () -> mock(PendingAdminInvitations.class))
            .withBean(OutboxOwnership.class, OutboxOwnership::unrestricted)
            .withBean(DataSource.class, () -> mock(DataSource.class));

    @Test
    void isInactiveWithoutTheSchedulerRole() {
        runner.run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(SchedulerOutboxPublisher.class);
        });
        for (String role : List.of("api", "worker")) {
            runner.withPropertyValues("APP_ROLE=" + role).run(context -> {
                assertThat(context).hasNotFailed()
                        .doesNotHaveBean(SchedulerOutboxPublisher.class)
                        .doesNotHaveBean(SchedulerOutboxRouteRegistry.class);
            });
        }
    }

    @Test
    void createsTheUnifiedPublisherAndRouteRegistryForTheSchedulerRole() {
        schedulerRunner()
                .withPropertyValues("OUTBOX_PUBLISH_BATCH_SIZE=7",
                        "OUTBOX_PUBLISH_CONFIRM_TIMEOUT_MS=1500", "OUTBOX_RECOVERY_INTERVAL_MS=0")
                .run(context -> {
                    assertThat(context).hasNotFailed()
                            .hasSingleBean(SchedulerOutboxPublisher.class)
                            .hasSingleBean(SchedulerOutboxRouteRegistry.class)
                            .hasSingleBean(SchedulerOutboxSettings.class);
                    assertThat(context.getBean(SchedulerOutboxRouteRegistry.class).routes())
                            .containsExactlyElementsOf(SchedulerOutboxRouteRegistry.BASELINE_ROUTES);
                    var settings = context.getBean(SchedulerOutboxSettings.class);
                    assertThat(settings.publishBatchSize()).isEqualTo(7);
                    assertThat(settings.publishConfirmTimeoutMs()).isEqualTo(1_500);
                    assertThat(settings.periodicRecoveryEnabled()).isFalse();
                });
    }

    @Test
    void acceptsFutureRouteBeansAndContributors() {
        schedulerRunner().withUserConfiguration(FutureRouteConfiguration.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SchedulerOutboxRouteRegistry.class).routes())
                    .hasSize(14)
                    .contains(new OutboxRoute("project2.task", "future.route"),
                            new OutboxRoute("project2.task", "future.contributor.route"));
        });
    }

    @Test
    void registersEveryConfiguredQaActivityShardWithoutChangingTheBaseline() {
        schedulerRunner()
                .withUserConfiguration(QaActivityRuntimeConfiguration.class)
                .withPropertyValues("QA_MQ_SHARD_COUNT=3")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(SchedulerOutboxRouteRegistry.BASELINE_ROUTES).hasSize(12);
                    assertThat(context.getBean(SchedulerOutboxRouteRegistry.class).routes())
                            .hasSize(15)
                            .contains(
                                    new OutboxRoute("project2.event",
                                            "qa.question-accepted.statistics.0"),
                                    new OutboxRoute("project2.event",
                                            "qa.question-accepted.statistics.1"),
                                    new OutboxRoute("project2.event",
                                            "qa.question-accepted.statistics.2"));
                });
    }

    @Test
    void apiRoleExposesTheActivityRouterWithoutCreatingASchedulerPublisher() {
        new ApplicationContextRunner()
                .withUserConfiguration(QaActivityRuntimeConfiguration.class,
                        SchedulerOutboxConfiguration.class)
                .withPropertyValues("APP_ROLE=api")
                .run(context -> {
                    assertThat(context).hasNotFailed()
                            .hasSingleBean(QaPorts.ActivityRouter.class)
                            .doesNotHaveBean(SchedulerOutboxPublisher.class)
                            .doesNotHaveBean(SchedulerOutboxRouteRegistry.class);
                });
    }

    @Test
    void rejectsAConflictingRouteContributionAtStartup() {
        schedulerRunner().withUserConfiguration(ConflictingRouteConfiguration.class).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .hasRootCauseInstanceOf(IllegalStateException.class)
                    .hasStackTraceContaining("Conflicting outbox route registration")
                    .hasStackTraceContaining("account.email-verification");
        });
    }

    @Test
    void rejectsMissingRabbitPublisherConfigurationForTheSchedulerRole() {
        runner.withPropertyValues("APP_ROLE=scheduler").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("RABBITMQ_HOST");
        });
    }

    private ApplicationContextRunner schedulerRunner() {
        return runner.withPropertyValues("APP_ROLE=scheduler",
                "RABBITMQ_HOST=127.0.0.1", "RABBITMQ_PORT=5672",
                "RABBITMQ_VHOST=/synthetic", "RABBITMQ_PUBLISHER_USERNAME=synthetic",
                "RABBITMQ_PUBLISHER_PASSWORD=synthetic", "OUTBOX_RECOVERY_INTERVAL_MS=0");
    }

    @Configuration(proxyBeanMethods = false)
    static class FutureRouteConfiguration {
        @Bean
        OutboxRoute futureRoute() {
            return new OutboxRoute("project2.task", "future.route");
        }

        @Bean
        SchedulerOutboxRouteContributor futureContributor() {
            return () -> List.of(new OutboxRoute("project2.task", "future.contributor.route"));
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ConflictingRouteConfiguration {
        @Bean
        SchedulerOutboxRouteContributor conflictingContributor() {
            return () -> List.of(SchedulerOutboxRouteRegistry.ACCOUNT_EMAIL_VERIFICATION);
        }
    }
}
