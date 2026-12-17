package io.github.iy88.project2.feedback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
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

class FeedbackIdentityChangeTest {
    private static final UUID SUBMITTER = UUID.randomUUID();
    private static final UUID MAINTAINER = UUID.randomUUID();
    private static final UUID ADMIN = UUID.randomUUID();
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
    void staleOrEligibleCurrentHandlerIsRetainedWithoutNotification() {
        FeedbackEntity feedback = feedback();
        when(repo.findForUpdate(feedback.id())).thenReturn(Optional.of(feedback));
        when(eligibility.eligibleHandler(MAINTAINER)).thenReturn(true);
        var evidence = new FeedbackPorts.Evidence(TARGET, "第一节", null, List.of(), List.of(MAINTAINER));
        when(targets.resolve(any(), any(), any(), any(), any(), any())).thenReturn(evidence);
        when(targets.isCurrentMaintainer(evidence, MAINTAINER)).thenReturn(true);

        assertThat(handling.reevaluateIdentityChangeFeedback(feedback.id(), MAINTAINER, NOW)).isFalse();

        assertThat(feedback.assigneeId()).isEqualTo(MAINTAINER);
        assertThat(feedback.revision()).isEqualTo(1);
        verify(repo, never()).addEvent(any());
        verify(registration, never()).register(any());
    }

    @Test
    void ineligibleHandlerFallsBackOnceAndReplaySkipsCurrentMissingAssignment() {
        FeedbackEntity feedback = feedback();
        when(repo.findForUpdate(feedback.id())).thenReturn(Optional.of(feedback));
        when(eligibility.eligibleHandler(MAINTAINER)).thenReturn(false);
        when(administrators.listActiveAdministratorIds()).thenReturn(Set.of(ADMIN));

        assertThat(handling.reevaluateIdentityChangeFeedback(feedback.id(), MAINTAINER, NOW)).isTrue();

        assertThat(feedback.assigneeId()).isNull();
        assertThat(feedback.stage()).isEqualTo(FeedbackStage.PENDING);
        assertThat(feedback.revision()).isEqualTo(2);
        ArgumentCaptor<FeedbackEventEntity> event = ArgumentCaptor.forClass(FeedbackEventEntity.class);
        verify(repo).addEvent(event.capture());
        assertThat(event.getValue().kind()).isEqualTo(FeedbackEventEntity.Kind.ASSIGNED);
        ArgumentCaptor<NotificationIntent> intent = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(registration).register(intent.capture());
        assertThat(intent.getValue().eventType()).isEqualTo(NotificationEvents.FEEDBACK_ADMIN_FALLBACK);
        assertThat(intent.getValue().recipientIds()).containsExactly(ADMIN);

        assertThat(handling.reevaluateIdentityChangeFeedback(feedback.id(), MAINTAINER, NOW)).isFalse();
        verify(repo).addEvent(any());
        verify(registration).register(any());
    }

    @Test
    void completedFeedbackKeepsItsResultEvenWhenLateIdentityChangeArrives() {
        FeedbackEntity feedback = feedback();
        feedback.accept(NOW.minusSeconds(10));
        feedback.conclude("已修正", "核对完成", false, feedback.handler(), NOW.minusSeconds(5));
        when(repo.findForUpdate(feedback.id())).thenReturn(Optional.of(feedback));
        when(eligibility.eligibleHandler(MAINTAINER)).thenReturn(false);

        assertThat(handling.reevaluateIdentityChangeFeedback(feedback.id(), MAINTAINER, NOW)).isFalse();

        assertThat(feedback.stage()).isEqualTo(FeedbackStage.REPLIED);
        assertThat(feedback.assigneeId()).isEqualTo(MAINTAINER);
        assertThat(feedback.conclusion().result()).isEqualTo("已修正");
        verify(repo, never()).addEvent(any());
        verify(registration, never()).register(any());
    }

    private static FeedbackEntity feedback() {
        FeedbackViews.FeedbackAssignee assignee = new FeedbackViews.FeedbackAssignee(MAINTAINER, "处理人", "teacher");
        return FeedbackEntity.create(UUID.randomUUID(),
                new FeedbackEntity.Draft(SUBMITTER, TARGET, "第一节", null, FeedbackType.SECTION_CONTENT,
                        "内容不一致", NOW.minusSeconds(60)),
                assignee, null, FeedbackDigests.sha256("v1"), "submit-key", FeedbackDigests.sha256("payload"));
    }
}
