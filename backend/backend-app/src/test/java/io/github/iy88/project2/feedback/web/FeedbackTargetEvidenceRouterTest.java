package io.github.iy88.project2.feedback.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.course.CoursePortsAdapter;
import io.github.iy88.project2.material.review.MaterialFeedbackPorts;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class FeedbackTargetEvidenceRouterTest {
    private final CoursePortsAdapter courses = mock(CoursePortsAdapter.class);
    private final MaterialFeedbackPorts materials = mock(MaterialFeedbackPorts.class);
    private final FeedbackTargetEvidenceRouter router = new FeedbackTargetEvidenceRouter(courses, materials);
    private final CoursePorts.Subject actor = new CoursePorts.Subject(UUID.randomUUID());
    private final List<FeedbackPorts.RelatedMaterial> materialsRequest = List.of();

    @Test
    void isThePrimaryTargetEvidencePortWhenBothSliceAdaptersArePresent() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(CoursePortsAdapter.class, () -> courses);
            context.registerBean(MaterialFeedbackPorts.class, () -> materials);
            context.register(FeedbackTargetEvidenceRouter.class);
            context.refresh();

            assertThat(context.getBean(FeedbackPorts.TargetEvidence.class))
                    .isInstanceOf(FeedbackTargetEvidenceRouter.class);
        }
    }

    @Test
    void routesMaterialTargetsToTheMaterialSlice() {
        UUID materialId = UUID.randomUUID();
        FeedbackPorts.Target target = new FeedbackPorts.Target(FeedbackPorts.TargetType.MATERIAL, materialId, null,
                null);
        FeedbackPorts.Evidence evidence = new FeedbackPorts.Evidence(target, "Material", null, List.of(), List.of());
        when(materials.resolve(actor, target, materialsRequest)).thenReturn(evidence);

        assertThat(router.resolve(actor, target, materialsRequest)).isSameAs(evidence);
        verify(materials).resolve(actor, target, materialsRequest);
        verifyNoInteractions(courses);
    }

    @Test
    void routesCourseChapterAndSectionTargetsToTheCourseSlice() {
        for (FeedbackPorts.TargetType type : List.of(FeedbackPorts.TargetType.COURSE,
                FeedbackPorts.TargetType.CHAPTER, FeedbackPorts.TargetType.SECTION)) {
            UUID courseId = UUID.randomUUID();
            UUID targetId = UUID.randomUUID();
            FeedbackPorts.Target target = new FeedbackPorts.Target(type, targetId, courseId, null);
            FeedbackPorts.Evidence evidence = new FeedbackPorts.Evidence(target, "Course", null, List.of(),
                    List.of());
            when(courses.resolve(actor, target, materialsRequest)).thenReturn(evidence);

            assertThat(router.resolve(actor, target, materialsRequest)).isSameAs(evidence);
            verify(courses).resolve(actor, target, materialsRequest);
        }
        verifyNoInteractions(materials);
    }
}
