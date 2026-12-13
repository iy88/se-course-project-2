package io.github.iy88.project2.feedback;

/** Assignment actions accepted by the transfer endpoint. */
enum FeedbackAssignmentAction {
    REQUEST_TRANSFER("request_transfer"),
    TAKE_OVER("take_over"),
    REASSIGN("reassign");

    private final String wireValue;

    FeedbackAssignmentAction(String wireValue) {
        this.wireValue = wireValue;
    }

    static FeedbackAssignmentAction parse(String raw) {
        for (FeedbackAssignmentAction candidate : values()) {
            if (candidate.wireValue.equals(raw)) {
                return candidate;
            }
        }
        throw FeedbackFailure.input("action");
    }
}
