package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;

import java.time.Instant;
import java.util.UUID;

record SubmissionDetails(UUID submitterId, UUID targetId, UUID courseId, UUID contentId, String label, UUID fileId,
        FeedbackType type, String description, Instant submittedAt) {
    SubmissionDetails(UUID submitterId, FeedbackPorts.Target target, String label, UUID fileId, FeedbackType type,
            String description, Instant submittedAt) {
        this(submitterId, target.targetId(), target.courseId(), target.contentId(), label, fileId, type,
                description, submittedAt);
    }
}
