package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationEvents;
import io.github.iy88.project2.notification.NotificationIntent;
import io.github.iy88.project2.notification.NotificationRegistration;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

class CourseIdentityChangeTest {
    private static final Instant NOW = Instant.parse("2026-12-16T09:00:00Z");

    private final CourseRepository repo = mock(CourseRepository.class);
    private final CourseAccountNames names = mock(CourseAccountNames.class);
    private final NotificationRegistration registration = mock(NotificationRegistration.class);
    private final ActiveAdministratorReader administrators = mock(ActiveAdministratorReader.class);
    private final CourseMaintenanceService service = new CourseMaintenanceService(repo, provider(names),
            provider(null), provider(registration), provider(administrators));
    private final UUID courseId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    @BeforeEach
    void setUp() {
        when(names.displayNames(anyCollection())).thenReturn(Map.of());
        when(repo.course(courseId, true)).thenReturn(Optional.of(course()));
        when(names.administrator(any())).thenReturn(false);
    }

    @Test
    void locksCourseThenRechecksCurrentRelationshipInsideTransaction() {
        when(repo.identityChangeAffectsCourse(courseId, accountId)).thenReturn(false);

        assertThat(service.reevaluateIdentityChangeCourse(courseId, accountId, "ACCOUNT_DISABLED", NOW))
                .isFalse();

        var order = inOrder(repo);
        order.verify(repo).course(courseId, true);
        order.verify(repo).identityChangeAffectsCourse(courseId, accountId);
        verify(repo, never()).openMaintenanceItemsForCourse(any());
        verify(repo, never()).flush();
        verify(registration, never()).register(any());
    }

    @Test
    void staleDisabledHandoffDoesNotEmitPoolRestoreNotificationWhenAccountIsCurrentlyEligible() {
        CourseMaintenanceItemEntity item = item("SHARED_POOL", null);
        when(repo.identityChangeAffectsCourse(courseId, accountId)).thenReturn(true);
        when(names.eligibleMaintainer(accountId)).thenReturn(true);
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainer(accountId)));
        when(repo.openMaintenanceItemsForCourse(courseId)).thenReturn(List.of(item));

        assertThat(service.reevaluateIdentityChangeCourse(courseId, accountId, "ACCOUNT_DISABLED", NOW))
                .isTrue();

        assertThat(item.revision).isEqualTo(1);
        assertThat(item.disposition).isEqualTo("SHARED_POOL");
        verify(repo, never()).persist(any());
        verify(registration, never()).register(any());
        verify(repo).flush();
    }

    @Test
    void ineligibleCurrentAccountClearsAssignmentAndNotifiesCurrentAdministrators() {
        CourseMaintenanceItemEntity item = item("ASSIGNED", accountId);
        UUID admin = UUID.randomUUID();
        when(repo.identityChangeAffectsCourse(courseId, accountId)).thenReturn(true);
        when(names.eligibleMaintainer(accountId)).thenReturn(false);
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainer(accountId)));
        when(repo.openMaintenanceItemsForCourse(courseId)).thenReturn(List.of(item));
        when(repo.pendingTransfer(item.id)).thenReturn(Optional.empty());
        when(repo.nextMaintenanceSeq(item.id)).thenReturn(2);
        when(administrators.listActiveAdministratorIds()).thenReturn(Set.of(admin));

        assertThat(service.reevaluateIdentityChangeCourse(courseId, accountId,
                "QUALIFICATION_REJECTED", NOW)).isTrue();

        assertThat(item.assigneeId).isNull();
        assertThat(item.disposition).isEqualTo("ADMIN_PENDING");
        assertThat(item.revision).isEqualTo(2);
        ArgumentCaptor<Object> persisted = ArgumentCaptor.forClass(Object.class);
        verify(repo).persist(persisted.capture());
        assertThat(persisted.getValue()).isInstanceOfSatisfying(CourseMaintenanceEventEntity.class,
                event -> assertThat(event.action).isEqualTo("ASSIGNEE_INELIGIBLE"));
        ArgumentCaptor<NotificationIntent> intent = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(registration).register(intent.capture());
        assertThat(intent.getValue().eventType()).isEqualTo(NotificationEvents.COURSE_ADMIN_FALLBACK);
        assertThat(intent.getValue().recipientIds()).containsExactly(admin);
    }

    private CourseMaintenanceItemEntity item(String disposition, UUID assigneeId) {
        CourseMaintenanceItemEntity item = new CourseMaintenanceItemEntity();
        item.id = UUID.randomUUID();
        item.courseId = courseId;
        item.sourceReviewRequestId = UUID.randomUUID();
        item.requirement = "补充内容";
        item.status = "OPEN";
        item.disposition = disposition;
        item.assigneeId = assigneeId;
        item.revision = 1;
        item.createdAt = NOW;
        item.updatedAt = NOW;
        return item;
    }

    private CourseMaintainerEntity maintainer(UUID accountId) {
        CourseMaintainerEntity maintainer = new CourseMaintainerEntity();
        maintainer.id = UUID.randomUUID();
        maintainer.courseId = courseId;
        maintainer.accountId = accountId;
        return maintainer;
    }

    private CourseEntity course() {
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.name = "课程";
        return course;
    }
}
