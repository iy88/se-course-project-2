package io.github.iy88.project2.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import org.junit.jupiter.api.Test;

class NotificationMigrationContractTest {
    @Test
    void createsNotificationOutboxWithSubjectEventAndTransferChecks() throws IOException {
        String sql;
        try (InputStream input = Objects.requireNonNull(getClass().getClassLoader()
                .getResourceAsStream("db/migration/V47__notification_create_tables.sql"))) {
            sql = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertThat(sql)
                .contains("'COURSE_REVIEW_REQUEST'", "'COURSE_REVIEW_SUBMITTED'", "'COURSE_CLAIMED'",
                        "'COURSE_TRANSFER_RESOLVED'", "'COURSE_PROGRESS_UPDATED'", "'COURSE_COMPLETED'")
                .contains("CONSTRAINT notification_outbox_subject_type_check")
                .contains("CONSTRAINT notification_outbox_event_type_check")
                .contains("CONSTRAINT notification_outbox_subject_event_check")
                .contains("CONSTRAINT notification_outbox_transfer_check")
                .contains("event_type = 'COURSE_TRANSFER_REQUESTED'")
                .contains("AND subject_type = 'COURSE_MAINTENANCE_ITEM'")
                .contains("AND transfer_id IS NOT NULL")
                .contains("OR (event_type <> 'COURSE_TRANSFER_REQUESTED' AND transfer_id IS NULL)")
                .contains("CREATE TABLE public.notification_outbox")
                .doesNotContain("ALTER TABLE");
    }
}
