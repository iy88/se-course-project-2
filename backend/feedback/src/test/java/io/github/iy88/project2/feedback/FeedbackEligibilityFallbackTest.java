package io.github.iy88.project2.feedback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationEvents;
import io.github.iy88.project2.notification.NotificationIntent;
import io.github.iy88.project2.notification.NotificationRegistration;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

class FeedbackEligibilityFallbackTest {
    private static final UUID SUBMITTER = UUID.randomUUID();
    private static final UUID MAINTAINER = UUID.randomUUID();
    private static final UUID ADMIN = UUID.randomUUID();
    private static final UUID SECOND_ADMIN = UUID.randomUUID();
    private static final UUID COURSE = UUID.randomUUID();
    private static final UUID CONTENT = UUID.randomUUID();
    private static final UUID SECTION = UUID.randomUUID();
    private static final FeedbackPorts.Target TARGET = new FeedbackPorts.Target(FeedbackPorts.TargetType.SECTION,
            SECTION, COURSE, CONTENT);
    private static final Instant NOW = Instant.parse("2026-12-16T09:00:00Z");

    private final FeedbackRepository repo = mock(FeedbackRepository.class);
    private final FeedbackTargets targets = mock(FeedbackTargets.class);
    private final NotificationRegistration registration = mock(NotificationRegistration.class);
    private final ActiveAdministratorReader administrators = mock(ActiveAdministratorReader.class);
    private final FeedbackEligibility eligibility = mock(FeedbackEligibility.class);
    private final FeedbackHandling handling = new FeedbackHandling(repo, targets, provider(registration),
            provider(administrators), provider(eligibility));

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    @BeforeEach
    void setUp() {
        when(repo.relatedMaterials(any())).thenReturn(List.of());
        when(repo.openTransferRequests(any(UUID.class))).thenReturn(List.of());
    }

    @Test
    void ineligibleAssignedUnfinishedFeedbackFallsBackAndNotifiesAdminsOnce() {
        FeedbackEntity feedback = feedback(MAINTAINER, "teacher");
        feedback.accept(NOW.minusSeconds(20));
        feedback.requestTransfer(NOW.minusSeconds(10));
        FeedbackTransferRequestEntity pending = FeedbackTransferRequestEntity.open(feedback.id(), feedback.assignee(),
                "请管理员处理", NOW.minusSeconds(9));
        when(repo.findUnrepliedByAssigneeForUpdate(MAINTAINER)).thenReturn(List.of(feedback));
        when(repo.openTransferRequests(feedback.id())).thenReturn(List.of(pending), List.of());
        when(eligibility.eligibleHandler(MAINTAINER)).thenReturn(false);
        when(administrators.listActiveAdministratorIds()).thenReturn(Set.of(ADMIN, SECOND_ADMIN));
        long before = feedback.revision();
        FeedbackStage stage = feedback.stage();

        int changed = handling.reevaluateAssigneeEligibility(MAINTAINER, NOW);

        assertThat(changed).isOne();
        assertThat(feedback.assigneeId()).isNull();
        assertThat(feedback.transferReason()).isEqualTo(FeedbackSubmissions.NO_MAINTAINER);
        assertThat(feedback.stage()).isEqualTo(stage);
        assertThat(feedback.revision()).isEqualTo(before + 1);
        assertThat(pending.closedAt()).isEqualTo(NOW);
        assertThat(pending.closedBy()).isEqualTo(MAINTAINER);
        assertThat(pending.closeOutcome()).isEqualTo("REASSIGNED");
        ArgumentCaptor<FeedbackEventEntity> event = ArgumentCaptor.forClass(FeedbackEventEntity.class);
        verify(repo).addEvent(event.capture());
        assertThat(event.getValue().kind()).isEqualTo(FeedbackEventEntity.Kind.ASSIGNED);
        assertThat(event.getValue().eventNote()).isEqualTo(FeedbackSubmissions.NO_MAINTAINER);
        ArgumentCaptor<NotificationIntent> intent = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(registration).register(intent.capture());
        assertThat(intent.getValue().eventType()).isEqualTo(NotificationEvents.FEEDBACK_ADMIN_FALLBACK);
        assertThat(intent.getValue().eventKey()).isEqualTo("assignment:" + feedback.revision());
        assertThat(intent.getValue().recipientIds()).containsExactlyInAnyOrder(ADMIN, SECOND_ADMIN);

        // A replayed delivery sees the already-cleared handler and writes nothing again.
        assertThat(handling.reevaluateAssigneeEligibility(MAINTAINER, NOW)).isZero();
        verify(repo, times(1)).addEvent(any());
        verify(registration, times(1)).register(any());
    }

    @Test
    void emptyAdministratorSnapshotKeepsFallbackRowWithoutNotification() {
        FeedbackEntity feedback = feedback(MAINTAINER, "teacher");
        feedback.accept(NOW.minusSeconds(5));
        when(repo.findUnrepliedByAssigneeForUpdate(MAINTAINER)).thenReturn(List.of(feedback));
        when(eligibility.eligibleHandler(MAINTAINER)).thenReturn(false);
        when(administrators.listActiveAdministratorIds()).thenReturn(Set.of());

        assertThat(handling.reevaluateAssigneeEligibility(MAINTAINER, NOW)).isOne();

        assertThat(feedback.assigneeId()).isNull();
        assertThat(feedback.transferReason()).isEqualTo(FeedbackSubmissions.NO_MAINTAINER);
        assertThat(feedback.stage()).isEqualTo(FeedbackStage.IN_PROGRESS);
        verify(repo).addEvent(any());
        verify(registration, never()).register(any());
    }

    @Test
    void administratorReadFailurePropagatesWithoutRegisteringIntent() {
        FeedbackEntity feedback = feedback(MAINTAINER, "teacher");
        FeedbackPorts.Evidence evidence = new FeedbackPorts.Evidence(TARGET, "第一节", null, List.of(), List.of());
        when(repo.findUnrepliedByAssigneeForUpdate(MAINTAINER)).thenReturn(List.of(feedback));
        when(eligibility.eligibleHandler(MAINTAINER)).thenReturn(true);
        when(targets.resolve(any(), any(), any(), any(), any(), any())).thenReturn(evidence);
        when(targets.isCurrentMaintainer(evidence, MAINTAINER)).thenReturn(false);
        when(administrators.listActiveAdministratorIds()).thenThrow(new ActiveAdministratorReader.Unavailable(null));

        assertThatThrownBy(() -> handling.reevaluateAssigneeEligibility(MAINTAINER, NOW))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(503);
                    assertThat(failure.code()).isEqualTo("FEEDBACK_UNAVAILABLE");
                });
        verify(registration, never()).register(any());
    }

    @Test
    void removedMaintainerRelationFallsBackWhileEligibleMaintainerKeepsAssignment() {
        FeedbackEntity removed = feedback(MAINTAINER, "teacher");
        FeedbackPorts.Evidence withoutMaintainer = new FeedbackPorts.Evidence(TARGET, "第一节", null, List.of(),
                List.of());
        when(repo.findUnrepliedByAssigneeForUpdate(MAINTAINER)).thenReturn(List.of(removed));
        when(eligibility.eligibleHandler(MAINTAINER)).thenReturn(true);
        when(targets.resolve(any(), any(), any(), any(), any(), any())).thenReturn(withoutMaintainer);
        when(targets.isCurrentMaintainer(withoutMaintainer, MAINTAINER)).thenReturn(false);
        when(administrators.listActiveAdministratorIds()).thenReturn(Set.of(ADMIN));

        assertThat(handling.reevaluateAssigneeEligibility(MAINTAINER, NOW)).isOne();
        assertThat(removed.assigneeId()).isNull();
        verify(registration).register(any());

        FeedbackEntity stillEligible = feedback(MAINTAINER, "teacher");
        FeedbackPorts.Evidence withMaintainer = new FeedbackPorts.Evidence(TARGET, "第一节", null, List.of(),
                List.of(MAINTAINER));
        when(repo.findUnrepliedByAssigneeForUpdate(MAINTAINER)).thenReturn(List.of(stillEligible));
        when(targets.resolve(any(), any(), any(), any(), any(), any())).thenReturn(withMaintainer);
        when(targets.isCurrentMaintainer(withMaintainer, MAINTAINER)).thenReturn(true);
        NotificationRegistration retainedRegistration = mock(NotificationRegistration.class);
        FeedbackHandling retained = new FeedbackHandling(repo, targets, provider(retainedRegistration),
                provider(administrators), provider(eligibility));

        assertThat(retained.reevaluateAssigneeEligibility(MAINTAINER, NOW)).isZero();
        assertThat(stillEligible.assigneeId()).isEqualTo(MAINTAINER);
        verify(retainedRegistration, never()).register(any());
    }

    @Test
    void inactiveHandlerCannotAcceptFeedback() {
        FeedbackEntity feedback = feedback(MAINTAINER, "teacher");
        when(repo.findForUpdate(feedback.id())).thenReturn(Optional.of(feedback));
        when(eligibility.eligibleHandler(MAINTAINER)).thenReturn(false);

        assertThatThrownBy(() -> handling.accept(MAINTAINER, AccessLevel.TEACHER, feedback.id(), 1L))
                .isInstanceOfSatisfying(FeedbackFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("FEEDBACK_FORBIDDEN"));
        verify(repo, never()).addEvent(any());
    }

    private static FeedbackEntity feedback(UUID assigneeId, String assigneeRole) {
        FeedbackViews.FeedbackAssignee assignee = new FeedbackViews.FeedbackAssignee(assigneeId, "处理人",
                assigneeRole);
        return FeedbackEntity.create(UUID.randomUUID(),
                new FeedbackEntity.Draft(SUBMITTER, TARGET, "第一节", null, FeedbackType.SECTION_CONTENT,
                        "内容不一致", NOW.minusSeconds(60)),
                assignee, null, FeedbackDigests.sha256("v1"), "submit-key", FeedbackDigests.sha256("payload"));
    }
}
