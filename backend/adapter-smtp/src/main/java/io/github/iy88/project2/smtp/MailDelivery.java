package io.github.iy88.project2.smtp;

import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface MailDelivery {
    /** Checks and records ownership immediately before submitting the message data. */
    Result sendHtml(String recipient, String subject, String html, BooleanSupplier beginSubmission);

    enum Result {
        NOT_SENT,
        TEMPORARY_REJECTION,
        REJECTED,
        UNKNOWN,
        ACCEPTED
    }
}
