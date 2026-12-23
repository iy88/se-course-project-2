package io.github.iy88.project2.qa.attachment.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.qa.access.QaCitationService;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import java.net.URI;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/** QA-08 HTTP projection: 302 only after the service has committed the open fact. */
class QaCitationControllerTest {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000301");
    private static final UUID SESSION = UUID.fromString("00000000-0000-4000-8000-000000000302");
    private static final UUID ANSWER = UUID.fromString("00000000-0000-4000-8000-000000000303");
    private static final UUID CITATION = UUID.fromString("00000000-0000-4000-8000-000000000304");
    private static final UUID VISIT = UUID.fromString("00000000-0000-4000-8000-000000000305");

    @Test
    void redirectCarriesNoStoreAndTheServiceAuthorizedLocation() {
        QaCitationService service = mock(QaCitationService.class);
        when(service.open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, CITATION, VISIT))
                .thenReturn("https://oss.example/get?sig=1#page=3");
        QaCitationController controller = new QaCitationController(service);

        ResponseEntity<Void> response = controller.open(new SessionAccess.Identity(ACTOR, AccessLevel.STUDENT),
                SESSION, ANSWER, CITATION, VISIT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(response.getHeaders().getLocation()).isEqualTo(URI.create("https://oss.example/get?sig=1#page=3"));
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("private, no-store");
        verify(service).open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, CITATION, VISIT);
    }

    @Test
    void rejectedOpenNeverProducesRedirectOrCacheableResponse() {
        QaCitationService service = mock(QaCitationService.class);
        QaAttachmentFailure failure = new QaAttachmentFailure(409, "VISIT_TARGET_CONFLICT", "conflict");
        when(service.open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, CITATION, VISIT)).thenThrow(failure);
        QaCitationController controller = new QaCitationController(service);

        assertThatThrownBy(() -> controller.open(new SessionAccess.Identity(ACTOR, AccessLevel.STUDENT),
                SESSION, ANSWER, CITATION, VISIT)).isSameAs(failure);
    }
}
