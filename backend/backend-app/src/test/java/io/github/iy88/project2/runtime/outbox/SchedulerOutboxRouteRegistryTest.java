package io.github.iy88.project2.runtime.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class SchedulerOutboxRouteRegistryTest {
    @Test
    void registersAllTwelveSchedulerRoutes() {
        assertThat(SchedulerOutboxRouteRegistry.BASELINE_ROUTES).containsExactly(
                new OutboxRoute("project2.task", "account.email-verification"),
                new OutboxRoute("project2.task", "account.avatar-cleanup"),
                new OutboxRoute("identity.changed.course", "identity.changed.course.0"),
                new OutboxRoute("identity.changed.feedback", "identity.changed.feedback.0"),
                new OutboxRoute("project2.task", "course.search"),
                new OutboxRoute("project2.task", "qa.index.write"),
                new OutboxRoute("project2.task", "qa.index.cleanup"),
                new OutboxRoute("project2.task", "material.extract"),
                new OutboxRoute("project2.task", "material.cleanup"),
                new OutboxRoute("project2.task", "notification.inbox"),
                new OutboxRoute("project2.task", "runtime.recover"),
                new OutboxRoute("project2.task", "statistics.material-open"));
        assertThat(SchedulerOutboxRouteRegistry.baseline().routes())
                .containsExactlyElementsOf(SchedulerOutboxRouteRegistry.BASELINE_ROUTES);
    }

    @Test
    void acceptsFutureRoutesWithoutChangingTheBaseline() {
        var future = new OutboxRoute("project2.task", "future.route");
        var registry = SchedulerOutboxRouteRegistry.withContributors(List.of(() -> List.of(future)));
        assertThat(registry.routes()).hasSize(13).containsAll(SchedulerOutboxRouteRegistry.BASELINE_ROUTES)
                .contains(future);
        assertThat(SchedulerOutboxRouteRegistry.baseline().routes()).doesNotContain(future);
    }

    @Test
    void rejectsConflictingOrInvalidRouteRegistrations() {
        assertThatThrownBy(() -> SchedulerOutboxRouteRegistry.withAdditionalRoutes(
                List.of(SchedulerOutboxRouteRegistry.ACCOUNT_EMAIL_VERIFICATION)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Conflicting outbox route registration")
                .hasMessageContaining("project2.task")
                .hasMessageContaining("account.email-verification");
        var duplicate = new OutboxRoute("project2.task", "future.route");
        assertThatThrownBy(() -> new SchedulerOutboxRouteRegistry(List.of(duplicate, duplicate)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("future.route");
        assertThatThrownBy(() -> SchedulerOutboxRouteRegistry.withContributors(
                List.of(() -> List.of(SchedulerOutboxRouteRegistry.COURSE_SEARCH))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("course.search");
        assertThatThrownBy(() -> new SchedulerOutboxRouteRegistry(List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SchedulerOutboxRouteRegistry(Arrays.asList((OutboxRoute) null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SchedulerOutboxRouteRegistry.withContributors(List.of(() -> null)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
