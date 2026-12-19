package io.github.iy88.project2.search.query;

import java.time.Instant;
import java.util.UUID;

/** The best hit of one course in one ranked list, with what the later rechecks need. */
record PathCandidate(UUID courseId, UUID contentId, UUID sectionId, UUID materialId,
        UUID materialVersionId, long materialEpoch, String documentKind, String title, String body,
        Instant firstPublishedAt, double pathScore) { }
