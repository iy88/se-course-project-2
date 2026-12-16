package io.github.iy88.project2.feedback;

import java.util.UUID;

/** Validated submission fields shared by the orchestration and the transactional writer. */
record FeedbackDraft(FeedbackType type, UUID targetId, String description, UUID courseId, UUID contentId) {
}
