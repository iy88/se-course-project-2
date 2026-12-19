package io.github.iy88.project2.course.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.course.CourseCoverService;
import io.github.iy88.project2.course.CourseViews;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class CourseCoverControllerTest {
    private final CourseCoverService covers = mock(CourseCoverService.class);
    private final CourseCoverController controller = new CourseCoverController(covers);
    private final SessionAccess.Identity identity = new SessionAccess.Identity(UUID.randomUUID(), AccessLevel.TEACHER);
    private final UUID courseId = UUID.randomUUID();
    private final UUID contentId = UUID.randomUUID();

    @Test
    void delegatesSignedUploadAndDraftCoverUpdates() {
        var ticket = new CourseCoverService.UploadTicket(UUID.randomUUID(), "image/png", "https://oss/put",
                Map.of("Content-Type", "image/png"), Instant.parse("2026-12-01T00:10:00Z"));
        when(covers.issueUpload(any(), eq(courseId),
                eq(new CourseCoverService.UploadRequest(1024L, "image/png")))).thenReturn(ticket);
        assertThat(controller.issueUpload(identity, courseId,
                new CourseCoverService.UploadRequest(1024L, "image/png"))).isEqualTo(ticket);
        var revision = new CourseViews.DraftRevision(3);
        when(covers.saveDraftCover(any(), eq(courseId), any())).thenReturn(revision);
        assertThat(controller.saveCover(identity, courseId,
                new CourseCoverService.CoverRequest(2L, UUID.randomUUID(), "image/png"))).isEqualTo(revision);
    }

    @Test
    void redirectsAuthorizedAndPublicCoversWithTheirCachePolicies() {
        when(covers.authorizedCoverUrl(any(), eq(courseId), eq(contentId)))
                .thenReturn("https://oss/private-signed");
        var authorized = controller.authorizedCover(identity, courseId, contentId);
        assertThat(authorized.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(authorized.getHeaders().getLocation()).hasToString("https://oss/private-signed");
        assertThat(authorized.getHeaders().getCacheControl()).isEqualTo("no-store, private");

        when(covers.publicCoverUrl(courseId)).thenReturn("https://oss/public-signed");
        var publicCover = controller.publicCover(courseId);
        assertThat(publicCover.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(publicCover.getHeaders().getLocation()).hasToString("https://oss/public-signed");
        assertThat(publicCover.getHeaders().getCacheControl()).isEqualTo("max-age=60, public");
    }
}
