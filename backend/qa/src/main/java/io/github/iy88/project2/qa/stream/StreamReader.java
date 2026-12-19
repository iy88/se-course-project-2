package io.github.iy88.project2.qa.stream;

import java.util.List;
import java.util.UUID;

/** Reads committed QA stream events from the authoritative PostgreSQL store. */
public interface StreamReader {
    Result readAfter(UUID sessionId, long afterSeq, int limit, long deleteRevision);

    record Result(boolean gap, List<StreamEvent> events) {
        public Result {
            events = List.copyOf(events);
        }

        public static Result gapFound() {
            return new Result(true, List.of());
        }

        public static Result of(List<StreamEvent> events) {
            return new Result(false, events);
        }
    }
}
