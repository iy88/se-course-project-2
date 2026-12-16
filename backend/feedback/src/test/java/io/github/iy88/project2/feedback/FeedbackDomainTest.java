package io.github.iy88.project2.feedback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.FeedbackPorts;

import org.junit.jupiter.api.Test;

class FeedbackDomainTest {

    @Test
    void parsesWireStagesCaseInsensitively() {
        assertThat(FeedbackStage.fromWire("PENDING")).contains(FeedbackStage.PENDING);
        assertThat(FeedbackStage.fromWire("in_progress")).contains(FeedbackStage.IN_PROGRESS);
        assertThat(FeedbackStage.fromWire("replied")).contains(FeedbackStage.REPLIED);
        assertThat(FeedbackStage.fromWire("unknown")).isEmpty();
        assertThat(FeedbackStage.fromWire(null)).isEmpty();
        assertThat(FeedbackStage.fromWire(" ")).isEmpty();
        assertThat(FeedbackStage.REPLIED.wireValue()).isEqualTo("replied");
    }

    @Test
    void parsesFeedbackTypesAgainstTheirTargetType() {
        assertThat(FeedbackType.parse("course", "course_metadata")).isEqualTo(FeedbackType.COURSE_METADATA);
        assertThat(FeedbackType.parse("section", "section_content")).isEqualTo(FeedbackType.SECTION_CONTENT);
        assertThat(FeedbackType.parseTargetType("material")).isEqualTo(FeedbackPorts.TargetType.MATERIAL);
        assertThat(FeedbackType.wire(FeedbackPorts.TargetType.CHAPTER)).isEqualTo("chapter");
    }

    @Test
    void rejectsMismatchedOrUnknownTypes() {
        assertThatThrownBy(() -> FeedbackType.parse("course", "section_content"))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure ->
                        assertThat(failure.status()).isEqualTo(422));
        assertThatThrownBy(() -> FeedbackType.parse("course", "unknown"))
                .isInstanceOf(FeedbackFailure.class);
        assertThatThrownBy(() -> FeedbackType.parse(null, "course_metadata"))
                .isInstanceOf(FeedbackFailure.class);
        assertThatThrownBy(() -> FeedbackType.parseTargetType("unknown"))
                .isInstanceOf(FeedbackFailure.class);
    }

    @Test
    void parsesAssignmentActions() {
        assertThat(FeedbackAssignmentAction.parse("request_transfer"))
                .isEqualTo(FeedbackAssignmentAction.REQUEST_TRANSFER);
        assertThat(FeedbackAssignmentAction.parse("take_over")).isEqualTo(FeedbackAssignmentAction.TAKE_OVER);
        assertThat(FeedbackAssignmentAction.parse("reassign")).isEqualTo(FeedbackAssignmentAction.REASSIGN);
        assertThatThrownBy(() -> FeedbackAssignmentAction.parse("unknown"))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure ->
                        assertThat(failure.status()).isEqualTo(422));
    }
}
