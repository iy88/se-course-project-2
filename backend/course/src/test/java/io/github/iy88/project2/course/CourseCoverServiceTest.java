package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class CourseCoverServiceTest {
    private final CourseRepository repo = mock(CourseRepository.class);
    private final CourseAccountNames names = mock(CourseAccountNames.class);
    private final MaterialPorts materials = mock(MaterialPorts.class);
    private final CourseCoverStorage storage = mock(CourseCoverStorage.class);
    private final CourseCoverService service = new CourseCoverService(repo, names, materials, storage);
    private final CourseSupport.Actor teacher = new CourseSupport.Actor(UUID.randomUUID(), "TEACHER", false);

    private void editable(UUID courseId, long revision) {
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.draftRevision = revision;
        when(repo.course(courseId, false)).thenReturn(Optional.of(course));
        when(repo.isMaintainer(courseId, teacher.accountId())).thenReturn(true);
    }

    @Test
    void issuesSignedUploadForSupportedImageSize() throws IOException {
        UUID courseId = UUID.randomUUID();
        editable(courseId, 0);
        Instant expires = Instant.now().plusSeconds(600);
        when(storage.objectKey(eq(courseId), any(UUID.class), eq("image/png"))).thenReturn("covers/image.png");
        when(storage.signUpload(eq("covers/image.png"), eq("image/png"), eq(2048L), any(Instant.class)))
                .thenReturn(new CourseCoverStorage.SignedUpload("https://oss.example/put",
                        Map.of("Content-Type", "image/png")));
        var ticket = service.issueUpload(teacher, courseId,
                new CourseCoverService.UploadRequest(2048L, "image/png"));
        assertThat(ticket.mediaType()).isEqualTo("image/png");
        assertThat(ticket.putUrl()).isEqualTo("https://oss.example/put");
        assertThat(ticket.requiredHeaders()).containsEntry("Content-Type", "image/png");
        assertThat(ticket.expiresAt()).isAfter(expires.minusSeconds(5));
        assertThat(ticket.uploadId()).isNotNull();
    }

    @Test
    void savesValidatedCoverAndClearsIt() throws IOException {
        UUID courseId = UUID.randomUUID();
        UUID uploadId = UUID.randomUUID();
        CourseContentEntity draft = new CourseContentEntity();
        draft.id = UUID.randomUUID();
        draft.courseId = courseId;
        draft.name = "带封面课程";
        editable(courseId, 4);
        when(repo.bumpDraftRevision(eq(courseId), eq(4L), any(Instant.class))).thenReturn(1);
        when(repo.draftContent(courseId)).thenReturn(Optional.of(draft));
        when(storage.objectKey(courseId, uploadId, "image/png")).thenReturn("covers/upload.png");
        when(storage.readBounded("covers/upload.png", CourseCoverContent.MAX_BYTES + 1))
                .thenReturn(Optional.of(png()));
        var saved = service.saveDraftCover(teacher, courseId,
                new CourseCoverService.CoverRequest(4L, uploadId, "image/png"));
        assertThat(saved.draftRevision()).isEqualTo(5);
        assertThat(draft.coverObjectKey).isEqualTo("covers/upload.png");
        assertThat(draft.coverMediaType).isEqualTo("image/png");
        CourseContentEntity baseline = new CourseContentEntity();
        baseline.id = draft.id;
        baseline.courseId = courseId;
        baseline.name = draft.name;
        assertThat(service.freezeDigest(draft)).isNotEqualTo(service.freezeDigest(baseline));

        when(repo.bumpDraftRevision(eq(courseId), eq(5L), any(Instant.class))).thenReturn(1);
        var cleared = service.saveDraftCover(teacher, courseId,
                new CourseCoverService.CoverRequest(5L, null, null));
        assertThat(cleared.draftRevision()).isEqualTo(6);
        assertThat(draft.coverObjectKey).isNull();
        assertThat(draft.coverMediaType).isNull();
    }

    @Test
    void rejectsMissingOrInvalidUpload() throws IOException {
        UUID courseId = UUID.randomUUID();
        UUID uploadId = UUID.randomUUID();
        CourseContentEntity draft = new CourseContentEntity();
        draft.id = UUID.randomUUID();
        draft.courseId = courseId;
        draft.coverObjectKey = "covers/old.png";
        draft.coverMediaType = "image/png";
        editable(courseId, 1);
        when(repo.bumpDraftRevision(eq(courseId), eq(1L), any(Instant.class))).thenReturn(1);
        when(repo.draftContent(courseId)).thenReturn(Optional.of(draft));
        when(storage.objectKey(courseId, uploadId, "image/png")).thenReturn("covers/upload.png");
        when(storage.readBounded(eq("covers/upload.png"), anyInt())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.saveDraftCover(teacher, courseId,
                new CourseCoverService.CoverRequest(1L, uploadId, "image/png")))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("COVER_UPLOAD_NOT_FOUND"));
        when(storage.readBounded(eq("covers/upload.png"), anyInt()))
                .thenReturn(Optional.of("not an image".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertThatThrownBy(() -> service.saveDraftCover(teacher, courseId,
                new CourseCoverService.CoverRequest(1L, uploadId, "image/png")))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_COVER_IMAGE"));
        assertThat(draft.coverObjectKey).isEqualTo("covers/old.png");
        verify(storage, never()).signRead(any(), any());
    }

    @Test
    void publicCoverUsesCurrentPublishedContentAndHidesMissingCovers() throws IOException {
        UUID courseId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.currentPublishedContentId = contentId;
        CourseContentEntity content = new CourseContentEntity();
        content.id = contentId;
        content.courseId = courseId;
        content.coverObjectKey = "covers/published.jpg";
        content.coverMediaType = "image/jpeg";
        when(repo.course(courseId, false)).thenReturn(Optional.of(course));
        when(repo.content(contentId)).thenReturn(Optional.of(content));
        when(storage.signRead(eq("covers/published.jpg"), any(Instant.class)))
                .thenReturn("https://oss.example/signed");
        assertThat(service.publicCoverUrl(courseId)).isEqualTo("https://oss.example/signed");
        content.coverObjectKey = null;
        assertThatThrownBy(() -> service.publicCoverUrl(courseId))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("COURSE_COVER_NOT_FOUND"));
    }

    private static byte[] png() throws IOException {
        var image = new BufferedImage(4, 3, BufferedImage.TYPE_INT_RGB);
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }
}
