package io.github.iy88.project2.course;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Binds a C-17 receipt to the command payload without retaining submitted text. */
final class CourseMaintenanceCommandReceipts {
    static final String OPERATION = "APPLY_COURSE_MAINTENANCE_ACTION";
    private static final int IDEMPOTENCY_KEY_MAX_LENGTH = 200;

    private CourseMaintenanceCommandReceipts() {
    }

    static String requireKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()
                || idempotencyKey.length() > IDEMPOTENCY_KEY_MAX_LENGTH) {
            throw CourseFailure.badRequest("INVALID_REQUEST", "Idempotency-Key is required.");
        }
        return idempotencyKey;
    }

    static String fingerprint(UUID itemId, UUID actorId, CourseMaintenanceService.ActionInput input) {
        List<String> parts = new ArrayList<>();
        parts.add("operation" + field(OPERATION));
        parts.add("item" + field(itemId.toString()));
        parts.add("actor" + field(actorId.toString()));
        parts.add("action" + field(input.action()));
        parts.add("expectedRevision" + field(Long.toString(input.expectedRevision())));
        parts.add("targetAccountId" + field(input.targetAccountId() == null ? null
                : input.targetAccountId().toString()));
        parts.add("transferId" + field(input.transferId() == null ? null : input.transferId().toString()));
        parts.add("progress" + field(input.progress()));
        parts.add("conclusion" + field(input.conclusion()));
        return CourseSupport.digest(parts);
    }

    private static String field(String value) {
        return value == null ? "-" : "=" + value.length() + ":" + value;
    }
}
