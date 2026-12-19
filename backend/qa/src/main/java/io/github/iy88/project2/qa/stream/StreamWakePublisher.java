package io.github.iy88.project2.qa.stream;

import java.util.UUID;

/** Post-commit wake transport boundary; messages carry only session id and committed sequence. */
public interface StreamWakePublisher {
    void publish(UUID sessionId, long throughSeq);
}
