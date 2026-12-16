package io.github.iy88.project2.course.publication;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.course.CourseFailure;
import io.github.iy88.project2.course.CoursePublicationService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CourseReceiptRecoveryTest {
    private final CoursePublicationService publications = mock(CoursePublicationService.class);
    private final CoursePublicationRuntimeSettings settings =
            new CoursePublicationRuntimeSettings(10, 3_000, 1_000, 2, 1_000);
    private final PublicationPort.Candidate first = candidate();
    private final PublicationPort.Candidate second = candidate();

    @Test
    void settlesBusinessConflictsAndContinuesWithOtherCandidates() {
        when(publications.pendingReceiptCandidates(2)).thenReturn(List.of(first, second));
        doThrow(CourseFailure.conflict("BINDING_MATERIAL_NOT_AVAILABLE", "unavailable"))
                .when(publications).applyLatestReceipt(first);

        new CourseReceiptRecovery(publications, settings).recoverOnce();

        verify(publications).applyLatestReceipt(first);
        verify(publications).applyLatestReceipt(second);
        verify(publications).settleActivationConflict(first, "BINDING_MATERIAL_NOT_AVAILABLE");
        verify(publications, never()).settleActivationConflict(org.mockito.ArgumentMatchers.eq(second), any());
    }

    @Test
    void transientFailuresStayPendingAndDoNotBlockTheNextCandidate() {
        when(publications.pendingReceiptCandidates(2)).thenReturn(List.of(first, second));
        doThrow(CourseFailure.unavailable()).when(publications).applyLatestReceipt(first);
        doThrow(new IllegalStateException("database")).when(publications).applyLatestReceipt(second);

        new CourseReceiptRecovery(publications, settings).recoverOnce();

        verify(publications).applyLatestReceipt(first);
        verify(publications).applyLatestReceipt(second);
        verify(publications, never()).settleActivationConflict(any(), any());
    }

    private static PublicationPort.Candidate candidate() {
        return new PublicationPort.Candidate(PublicationPort.Kind.COURSE, UUID.randomUUID(), UUID.randomUUID(),
                1, "sha256:input");
    }
}
