package io.github.iy88.project2.course;

import java.util.UUID;

/** Stable browser-facing URLs for public and authorized course cover reads. */
final class CourseCoverUrls {
    private CourseCoverUrls() { }

    static String publicUrl(UUID courseId, String objectKey) {
        return objectKey == null ? null : "/api/v1/public/course-covers/" + courseId;
    }

    static String authorizedUrl(UUID courseId, UUID contentId, String objectKey) {
        return objectKey == null ? null : "/api/v1/courses/" + courseId + "/covers/" + contentId
                + "?v=" + Integer.toUnsignedString(objectKey.hashCode(), 16);
    }
}
