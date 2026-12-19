package io.github.iy88.project2.course;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Issues cover uploads and persists the frozen cover reference in draft course content. */
@Service
public class CourseCoverService extends CourseSupport {
    private static final Duration TICKET_LIFE = Duration.ofMinutes(10);
    private static final Duration READ_LIFE = Duration.ofMinutes(5);
    private final CourseCoverStorage storage;

    public CourseCoverService(CourseRepository repo, CourseAccountNames accountNames, MaterialPorts materials,
            CourseCoverStorage storage) {
        super(repo, accountNames, materials);
        this.storage = storage;
    }

    public record UploadRequest(Long sizeBytes, String mediaType) { }

    public record UploadTicket(UUID uploadId, String mediaType, String putUrl, Map<String, String> requiredHeaders,
            Instant expiresAt) { }

    public record CoverRequest(Long draftRevision, UUID uploadId, String mediaType) { }

    @Transactional(readOnly = true)
    public UploadTicket issueUpload(Actor actor, UUID courseId, UploadRequest request) {
        requireEditor(courseId, actor);
        validateUpload(request);
        UUID uploadId = UUID.randomUUID();
        Instant expiresAt = Instant.now().plus(TICKET_LIFE);
        String objectKey = storage.objectKey(courseId, uploadId, request.mediaType());
        try {
            var signed = storage.signUpload(objectKey, request.mediaType(), request.sizeBytes(), expiresAt);
            return new UploadTicket(uploadId, request.mediaType(), signed.url(), signed.headers(), expiresAt);
        } catch (IOException unavailable) {
            throw CourseFailure.unavailable();
        }
    }

    @Transactional
    public CourseViews.DraftRevision saveDraftCover(Actor actor, UUID courseId, CoverRequest request) {
        CourseEntity course = requireEditor(courseId, actor);
        if (request == null || request.draftRevision() == null || request.draftRevision() < 0) {
            throw CourseFailure.badRequest("INVALID_REQUEST", "A draft revision is required.");
        }
        bumpRevision(courseId, request.draftRevision(), course);
        CourseContentEntity draft = draft(courseId);
        if (request.uploadId() == null) {
            draft.coverObjectKey = null;
            draft.coverMediaType = null;
            repo.flush();
            return new CourseViews.DraftRevision(request.draftRevision() + 1);
        }
        if (!CourseCoverContent.supportsMediaType(request.mediaType())) {
            throw CourseFailure.invalidInput("INVALID_COVER_IMAGE", "Upload a valid JPG or PNG cover image.");
        }
        String objectKey = storage.objectKey(courseId, request.uploadId(), request.mediaType());
        byte[] bytes;
        try {
            Optional<byte[]> stored = storage.readBounded(objectKey, CourseCoverContent.MAX_BYTES + 1);
            if (stored.isEmpty()) {
                throw CourseFailure.conflict("COVER_UPLOAD_NOT_FOUND", "Upload the cover image before saving.");
            }
            bytes = stored.get();
        } catch (IOException unavailable) {
            throw CourseFailure.unavailable();
        }
        String mediaType = CourseCoverContent.validate(bytes, request.mediaType());
        draft.coverObjectKey = objectKey;
        draft.coverMediaType = mediaType;
        repo.flush();
        return new CourseViews.DraftRevision(request.draftRevision() + 1);
    }

    @Transactional(readOnly = true)
    public String authorizedCoverUrl(Actor actor, UUID courseId, UUID contentId) {
        requireEditor(courseId, actor);
        CourseContentEntity content = repo.content(contentId)
                .filter(value -> value.courseId.equals(courseId))
                .orElseThrow(() -> CourseFailure.notFound("COURSE_COVER_NOT_FOUND", "Course cover not found."));
        return signedRead(content.coverObjectKey);
    }

    @Transactional(readOnly = true)
    public String publicCoverUrl(UUID courseId) {
        CourseEntity course = repo.course(courseId, false)
                .orElseThrow(() -> CourseFailure.notFound("COURSE_COVER_NOT_FOUND", "Course cover not found."));
        if (course.currentPublishedContentId == null) {
            throw CourseFailure.notFound("COURSE_COVER_NOT_FOUND", "Course cover not found.");
        }
        CourseContentEntity content = repo.content(course.currentPublishedContentId)
                .orElseThrow(() -> CourseFailure.notFound("COURSE_COVER_NOT_FOUND", "Course cover not found."));
        return signedRead(content.coverObjectKey);
    }

    private String signedRead(String objectKey) {
        if (objectKey == null) {
            throw CourseFailure.notFound("COURSE_COVER_NOT_FOUND", "Course cover not found.");
        }
        try {
            return storage.signRead(objectKey, Instant.now().plus(READ_LIFE));
        } catch (IOException unavailable) {
            throw CourseFailure.unavailable();
        }
    }

    private static void validateUpload(UploadRequest request) {
        if (request == null || request.sizeBytes() == null || request.sizeBytes() < 1
                || request.sizeBytes() > CourseCoverContent.MAX_BYTES) {
            throw CourseFailure.invalidInput("INVALID_COVER_UPLOAD", "Cover image size must be between 1 byte and 5 MB.");
        }
        if (!CourseCoverContent.supportsMediaType(request.mediaType())) {
            throw CourseFailure.invalidInput("INVALID_COVER_IMAGE", "Upload a valid JPG or PNG cover image.");
        }
    }
}
