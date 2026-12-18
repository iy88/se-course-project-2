package io.github.iy88.project2.course;

import java.time.Instant;
import java.util.UUID;

/** Projection of a course that currently has a published content pointer. */
public record CoursePublicRow(UUID courseId, UUID contentId, long publicationEpoch, Instant firstPublishedAt, String name,
        String intro, UUID categoryId, String coverObjectKey) { }
