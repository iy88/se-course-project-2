package io.github.iy88.project2.feedback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

class FeedbackNotificationsTest {
    private static final UUID SUBMITTER = UUID.randomUUID();
    private static final UUID MAINTAINER = UUID.randomUUID();
    private static final UUID ADMIN = UUID.randomUUID();
    private static final UUID COURSE = UUID.randomUUID();
    private static final UUID CONTENT = UUID.randomUUID();
    private static final UUID SECTION = UUID.randomUUID();
    private static final UUID MATERIAL = UUID.randomUUID();
    private static final FeedbackPorts.Target TARGET = new FeedbackPorts.Target(FeedbackPorts.TargetType.SECTION,
            SECTION, COURSE, CONTENT);
    private static final FeedbackPorts.Evidence MATERIAL_EVIDENCE = new FeedbackPorts.Evidence(
            new FeedbackPorts.Target(FeedbackPorts.TargetType.MATERIAL, MATERIAL, COURSE, CONTENT),
            "课程资料", UUID.randomUUID(), List.of(), List.of());

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    @Test
    void fallbackSubmissionNotifiesAdministratorsOnlyWhenNoMaintainerExists() {
        FeedbackRepository repo = mock(FeedbackRepository.class);
        FeedbackTargets targets = mock(FeedbackTargets.class);
        NotificationRegistration registration = mock(NotificationRegistration.class);
        ActiveAdministratorReader admins = mock(ActiveAdministratorReader.class);
        when(admins.listActiveAdministratorIds()).thenReturn(Set.of(ADMIN));
        FeedbackPorts.Evidence evidence = MATERIAL_EVIDENCE;
        when(targets.maintainer(evidence)).thenReturn(null);
        when(targets.actor(any(), any())).thenReturn(
                new FeedbackViews.FeedbackAssignee(SUBMITTER, "学生", "student"));
        when(repo.findByBusinessKey(any(), any(), any())).thenReturn(Optional.empty());
        FeedbackSubmissionWriter writer = new FeedbackSubmissionWriter(repo, targets, provider(registration),
                provider(admins));
        FeedbackDraft draft = new FeedbackDraft(FeedbackType.MATERIAL_CONTENT, MATERIAL, "内容不一致",
                COURSE, CONTENT);

        writer.create(SUBMITTER, AccessLevel.STUDENT, "key-1", "hash", draft, evidence, "fingerprint",
                List.of());

        var persisted = ArgumentCaptor.forClass(FeedbackEntity.class);
        verify(repo).add(persisted.capture());
        FeedbackEntity feedback = persisted.getValue();
        ArgumentCaptor<NotificationIntent> captor = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(registration).register(captor.capture());
        assertThat(captor.getValue().subjectType()).isEqualTo(NotificationEvents.FEEDBACK);
        assertThat(captor.getValue().subjectId()).isEqualTo(feedback.id());
        assertThat(captor.getValue().eventKey()).isEqualTo("created");
        assertThat(captor.getValue().eventType()).isEqualTo(NotificationEvents.FEEDBACK_ADMIN_FALLBACK);
        assertThat(captor.getValue().recipientIds()).containsExactly(ADMIN);

        when(targets.maintainer(evidence)).thenReturn(
                new FeedbackViews.FeedbackAssignee(MAINTAINER, "教师", "teacher"));
        NotificationRegistration normalRegistration = mock(NotificationRegistration.class);
        FeedbackSubmissionWriter normal = new FeedbackSubmissionWriter(repo, targets, provider(normalRegistration),
                provider(admins));
        when(repo.findByBusinessKey(any(), any(), any())).thenReturn(Optional.empty());
        normal.create(SUBMITTER, AccessLevel.STUDENT, "key-2", "hash2", draft, evidence, "fingerprint2",
                List.of());
        verify(normalRegistration, never()).register(any());

        when(targets.maintainer(evidence)).thenReturn(null);
        when(admins.listActiveAdministratorIds()).thenThrow(new ActiveAdministratorReader.Unavailable(null));
        assertThatThrownBy(() -> writer.create(SUBMITTER, AccessLevel.STUDENT, "key-3", "hash3", draft,
                evidence, "fingerprint3", List.of()))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(503);
                    assertThat(failure.code()).isEqualTo("FEEDBACK_UNAVAILABLE");
                });
    }

    @Test
    void emptyAdministratorSnapshotLeavesFallbackWithoutAnIntent() {
        FeedbackRepository repo = mock(FeedbackRepository.class);
        FeedbackTargets targets = mock(FeedbackTargets.class);
        NotificationRegistration registration = mock(NotificationRegistration.class);
        ActiveAdministratorReader admins = mock(ActiveAdministratorReader.class);
        when(admins.listActiveAdministratorIds()).thenReturn(Set.of());
        FeedbackPorts.Evidence evidence = MATERIAL_EVIDENCE;
        when(targets.maintainer(evidence)).thenReturn(null);
        when(targets.actor(any(), any())).thenReturn(
                new FeedbackViews.FeedbackAssignee(SUBMITTER, "学生", "student"));
        when(repo.findByBusinessKey(any(), any(), any())).thenReturn(Optional.empty());
        FeedbackSubmissionWriter writer = new FeedbackSubmissionWriter(repo, targets, provider(registration),
                provider(admins));
        writer.create(SUBMITTER, AccessLevel.STUDENT, "key", "hash",
                new FeedbackDraft(FeedbackType.MATERIAL_CONTENT, MATERIAL, "说明", COURSE, CONTENT),
                evidence, "fingerprint", List.of());
        verify(registration, never()).register(any());
    }

    @Test
    void conclusionDisputeTransferAndActualAssignmentRegisterTheirEvents() {
        FeedbackRepository repo = mock(FeedbackRepository.class);
        FeedbackTargets targets = mock(FeedbackTargets.class);
        NotificationRegistration registration = mock(NotificationRegistration.class);
        ActiveAdministratorReader admins = mock(ActiveAdministratorReader.class);
        when(admins.listActiveAdministratorIds()).thenReturn(Set.of(ADMIN));
        FeedbackHandling handling = new FeedbackHandling(repo, targets, provider(registration), provider(admins));
        FeedbackEntity feedback = feedback(new FeedbackViews.FeedbackAssignee(MAINTAINER, "教师", "teacher"));
        when(repo.findForUpdate(feedback.id())).thenReturn(Optional.of(feedback));
        when(repo.relatedMaterials(feedback.id())).thenReturn(List.of());
        when(repo.openTransferRequests(feedback.id())).thenReturn(List.of());
        when(repo.disputeCount(feedback.id())).thenReturn(1L);
        when(targets.actor(SUBMITTER, "student")).thenReturn(
                new FeedbackViews.FeedbackAssignee(SUBMITTER, "学生", "student"));

        Instant now = Instant.now();
        feedback.accept(now);
        handling.conclude(MAINTAINER, AccessLevel.TEACHER, feedback.id(),
                new FeedbackCommands.Conclusion("已更正", "依据", false, 2L));
        ArgumentCaptor<NotificationIntent> conclusion = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(registration).register(conclusion.capture());
        assertThat(conclusion.getValue().eventType()).isEqualTo(NotificationEvents.FEEDBACK_REPLIED);
        assertThat(conclusion.getValue().eventKey()).isEqualTo("conclusion:3");
        assertThat(conclusion.getValue().recipientIds()).containsExactly(SUBMITTER);

        handling.dispute(SUBMITTER, AccessLevel.STUDENT, feedback.id(),
                new FeedbackCommands.Dispute("结论依据不足"));
        ArgumentCaptor<NotificationIntent> dispute = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(registration, org.mockito.Mockito.times(2)).register(dispute.capture());
        assertThat(dispute.getAllValues().get(1).eventType()).isEqualTo(NotificationEvents.FEEDBACK_DISPUTED);
        assertThat(dispute.getAllValues().get(1).eventKey()).isEqualTo("dispute:4");
        assertThat(dispute.getAllValues().get(1).recipientIds()).containsExactly(ADMIN);
    }

    @Test
    void requestTransferAndHandlerChangeNotifyTheRightRecipientsOnce() {
        FeedbackRepository repo = mock(FeedbackRepository.class);
        FeedbackTargets targets = mock(FeedbackTargets.class);
        NotificationRegistration registration = mock(NotificationRegistration.class);
        ActiveAdministratorReader admins = mock(ActiveAdministratorReader.class);
        when(admins.listActiveAdministratorIds()).thenReturn(Set.of(ADMIN));
        when(targets.administrator(ADMIN)).thenReturn(
                new FeedbackViews.FeedbackAssignee(ADMIN, "管理员", "admin"));
        FeedbackHandling handling = new FeedbackHandling(repo, targets, provider(registration), provider(admins));
        FeedbackEntity feedback = feedback(new FeedbackViews.FeedbackAssignee(MAINTAINER, "教师", "teacher"));
        when(repo.findForUpdate(feedback.id())).thenReturn(Optional.of(feedback));
        when(repo.relatedMaterials(feedback.id())).thenReturn(List.of());
        when(repo.openTransferRequests(feedback.id())).thenReturn(List.of());
        feedback.accept(Instant.now());

        handling.assign(MAINTAINER, AccessLevel.TEACHER, feedback.id(),
                new FeedbackCommands.Assignment("request_transfer", "请复核", 2L, null));
        handling.assign(ADMIN, AccessLevel.ADMIN, feedback.id(),
                new FeedbackCommands.Assignment("take_over", "管理员接管", 3L, null));

        ArgumentCaptor<NotificationIntent> captor = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(registration, org.mockito.Mockito.times(2)).register(captor.capture());
        NotificationIntent transfer = captor.getAllValues().get(0);
        assertThat(transfer.eventType()).isEqualTo(NotificationEvents.FEEDBACK_TRANSFER_REQUESTED);
        assertThat(transfer.eventKey()).isEqualTo("assignment:3");
        assertThat(transfer.recipientIds()).containsExactly(ADMIN);
        NotificationIntent assigned = captor.getAllValues().get(1);
        assertThat(assigned.eventType()).isEqualTo(NotificationEvents.FEEDBACK_ASSIGNED);
        assertThat(assigned.eventKey()).isEqualTo("assignment:4");
        assertThat(assigned.recipientIds()).containsExactly(ADMIN);

        FeedbackEntity sameHandler = feedback(new FeedbackViews.FeedbackAssignee(ADMIN, "管理员", "admin"));
        when(repo.findForUpdate(sameHandler.id())).thenReturn(Optional.of(sameHandler));
        when(repo.openTransferRequests(sameHandler.id())).thenReturn(List.of());
        sameHandler.accept(Instant.now());
        NotificationRegistration sameRegistration = mock(NotificationRegistration.class);
        FeedbackHandling unchanged = new FeedbackHandling(repo, targets, provider(sameRegistration), provider(admins));
        unchanged.assign(ADMIN, AccessLevel.ADMIN, sameHandler.id(),
                new FeedbackCommands.Assignment("take_over", "继续处理", 2L, null));
        verify(sameRegistration, never()).register(any());
    }

    private static FeedbackEntity feedback(FeedbackViews.FeedbackAssignee assignee) {
        return FeedbackEntity.create(UUID.randomUUID(),
                new FeedbackEntity.Draft(SUBMITTER, TARGET, "第一节", null, FeedbackType.SECTION_CONTENT,
                        "内容不一致", Instant.now()),
                assignee, null, FeedbackDigests.sha256("v1"), "submit-key", FeedbackDigests.sha256("payload"));
    }
}
