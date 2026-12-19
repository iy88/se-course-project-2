package io.github.iy88.project2.feedback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.FeedbackPorts;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class FeedbackDomainTest {

    @Test
    void courseMetadataResolvesTheCourseFromItsTargetId() {
        var course = UUID.randomUUID();
        var content = UUID.randomUUID();
        var targets = new FeedbackTargets((subject, target, materials) ->
                new FeedbackPorts.Evidence(target, "Climate", null, List.of(), List.of()), null);
        var evidence = targets.resolve(UUID.randomUUID(), FeedbackType.COURSE_METADATA,
                course, null, content, List.of());
        assertThat(evidence.target().courseId()).isEqualTo(course);
        assertThat(evidence.target().contentId()).isEqualTo(content);
    }

    @Test
    void parsesWireStagesTypesAndAssignmentActions() {
        assertThat(FeedbackStage.fromWire("PENDING")).contains(FeedbackStage.PENDING);
        assertThat(FeedbackStage.fromWire("in_progress")).contains(FeedbackStage.IN_PROGRESS);
        assertThat(FeedbackStage.fromWire("replied")).contains(FeedbackStage.REPLIED);
        assertThat(FeedbackStage.REPLIED.wireValue()).isEqualTo("replied");
        assertThat(FeedbackType.parse("course", "course_metadata")).isEqualTo(FeedbackType.COURSE_METADATA);
        assertThat(FeedbackType.parse("section", "section_content")).isEqualTo(FeedbackType.SECTION_CONTENT);
        assertThat(FeedbackType.parseTargetType("material")).isEqualTo(FeedbackPorts.TargetType.MATERIAL);
        assertThat(FeedbackType.wire(FeedbackPorts.TargetType.CHAPTER)).isEqualTo("chapter");
        assertThat(FeedbackAssignmentAction.parse("request_transfer"))
                .isEqualTo(FeedbackAssignmentAction.REQUEST_TRANSFER);
        assertThat(FeedbackAssignmentAction.parse("take_over")).isEqualTo(FeedbackAssignmentAction.TAKE_OVER);
        assertThat(FeedbackAssignmentAction.parse("reassign")).isEqualTo(FeedbackAssignmentAction.REASSIGN);
    }

    @Test
    void rejectsUnknownOrMismatchedWireValues() {
        assertThat(FeedbackStage.fromWire("unknown")).isEmpty();
        assertThat(FeedbackStage.fromWire(null)).isEmpty();
        assertThat(FeedbackStage.fromWire(" ")).isEmpty();
        assertThatThrownBy(() -> FeedbackType.parse("course", "section_content"))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure ->
                        assertThat(failure.status()).isEqualTo(422));
        assertThatThrownBy(() -> FeedbackType.parse("course", "unknown"))
                .isInstanceOf(FeedbackFailure.class);
        assertThatThrownBy(() -> FeedbackType.parse(null, "course_metadata"))
                .isInstanceOf(FeedbackFailure.class);
        assertThatThrownBy(() -> FeedbackType.parseTargetType("unknown"))
                .isInstanceOf(FeedbackFailure.class);
        assertThatThrownBy(() -> FeedbackAssignmentAction.parse("unknown"))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure ->
                        assertThat(failure.status()).isEqualTo(422));
    }

    @Test
    void preservesTypedEvidenceFailuresInsteadOfHidingThemAsUnavailable() {
        var targets = new FeedbackTargets((subject, target, materials) -> {
            throw new FeedbackFailure(422, "FEEDBACK_TARGET_NOT_FEEDBACKABLE", "unavailable version");
        }, null);

        assertThatThrownBy(() -> targets.resolve(UUID.randomUUID(), FeedbackType.MATERIAL_CONTENT,
                UUID.randomUUID(), null, null, List.of()))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(422);
                    assertThat(failure.code()).isEqualTo("FEEDBACK_TARGET_NOT_FEEDBACKABLE");
                });
    }
}
