package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class FeedbackQueriesTest {
    private static final UUID SUBMITTER = UUID.randomUUID();
    private static final UUID MAINTAINER = UUID.randomUUID();
    private static final UUID STRANGER = UUID.randomUUID();
    private static final UUID COURSE = UUID.randomUUID();
    private static final UUID CONTENT = UUID.randomUUID();
    private static final UUID SECTION = UUID.randomUUID();
    private static final FeedbackPorts.Target TARGET = new FeedbackPorts.Target(FeedbackPorts.TargetType.SECTION,
            SECTION, COURSE, CONTENT);

    private final FeedbackRepository feedbacks = mock(FeedbackRepository.class);
    private final FeedbackQueries queries = new FeedbackQueries(feedbacks, emptyMaterialRevisions());
    private FeedbackEntity feedback;

    @BeforeEach
    void setUp() {
        feedback = FeedbackEntity.create(UUID.randomUUID(),
                new FeedbackEntity.Draft(SUBMITTER, TARGET, "第一节", null, FeedbackType.SECTION_CONTENT,
                        "本节示例与课程表述不一致", Instant.now()),
                new FeedbackViews.FeedbackAssignee(MAINTAINER, "李老师", "teacher"), null,
                FeedbackDigests.sha256("v1"), "submit-key-1", FeedbackDigests.sha256("payload"));
        when(feedbacks.find(feedback.id())).thenReturn(Optional.of(feedback));
        when(feedbacks.relatedMaterials(feedback.id())).thenReturn(List.of());
        when(feedbacks.events(feedback.id())).thenReturn(List.of());
    }

    @Test
    void hidesFeedbackFromAnAccountWithoutAViewingRole() {
        assertThatThrownBy(() -> queries.detail(STRANGER, AccessLevel.STUDENT, feedback.id()))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(404);
                    assertThat(failure.code()).isEqualTo("FEEDBACK_NOT_FOUND");
                });
    }

    @Test
    void showsTheSubmitterViewWithoutMaterialRevisionsWhenThePortIsAbsent() {
        var detail = queries.detail(SUBMITTER, AccessLevel.STUDENT, feedback.id());

        assertThat(detail).isInstanceOf(FeedbackViews.StudentFeedbackDetail.class);
        var student = (FeedbackViews.StudentFeedbackDetail) detail;
        assertThat(student.stage()).isEqualTo("pending");
        assertThat(student.targetType()).isEqualTo("section");
        assertThat(student.canDispute()).isFalse();
        assertThat(student.materialRevisions()).isEmpty();
        assertThat(student.evidenceSummary().count()).isEqualTo(1);
    }

    @Test
    void rejectsInboxReadsFromAccountsWithoutHandlingCapability() {
        assertThatThrownBy(() -> queries.inbox(SUBMITTER, AccessLevel.PENDING_TEACHER, null, false, 1, 20))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(403);
                    assertThat(failure.code()).isEqualTo("FEEDBACK_FORBIDDEN");
                });
    }

    private static ObjectProvider<FeedbackPorts.MaterialRevisions> emptyMaterialRevisions() {
        return new StaticListableBeanFactory().getBeanProvider(FeedbackPorts.MaterialRevisions.class);
    }
}
