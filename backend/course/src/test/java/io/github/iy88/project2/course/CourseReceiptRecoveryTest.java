package io.github.iy88.project2.course;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.PublicationPort;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CourseReceiptRecoveryTest {
    private final CoursePublicationService publications = mock(CoursePublicationService.class);
    private final PublicationPort.Candidate first = candidate();
    private final PublicationPort.Candidate second = candidate();
    private final CourseReceiptRecovery recovery = new CourseReceiptRecovery(publications, 2);

    @Test
    void settlesBusinessConflictsAndContinuesWithOtherCandidates() {
        when(publications.pendingReceiptCandidates(2)).thenReturn(List.of(first, second));
        doThrow(CourseFailure.conflict("BINDING_MATERIAL_NOT_AVAILABLE", "unavailable"))
                .when(publications).applyLatestReceipt(first);

        recovery.recoverOnce();

        verify(publications).applyLatestReceipt(first);
        verify(publications).applyLatestReceipt(second);
        verify(publications).settleActivationConflict(first, "BINDING_MATERIAL_NOT_AVAILABLE");
        verify(publications, never()).settleActivationConflict(eq(second), any());
    }

    @Test
    void transientFailuresStayPendingAndDoNotBlockTheNextCandidate() {
        when(publications.pendingReceiptCandidates(2)).thenReturn(List.of(first, second));
        doThrow(CourseFailure.unavailable()).when(publications).applyLatestReceipt(first);
        doThrow(new IllegalStateException("database")).when(publications).applyLatestReceipt(second);

        recovery.recoverOnce();

        verify(publications).applyLatestReceipt(first);
        verify(publications).applyLatestReceipt(second);
        verify(publications, never()).settleActivationConflict(any(), any());
    }

    @Test
    void pendingMaterialDependencyStaysPendingForTheRecoveryScan() {
        when(publications.pendingReceiptCandidates(2)).thenReturn(List.of(first, second));
        doThrow(CourseFailure.conflict("BINDING_MATERIAL_PENDING", "pending"))
                .when(publications).applyLatestReceipt(first);

        recovery.recoverOnce();

        verify(publications).applyLatestReceipt(first);
        verify(publications).applyLatestReceipt(second);
        verify(publications, never()).settleActivationConflict(eq(first), any());
        verify(publications, never()).settleActivationConflict(eq(second), any());
    }

    @Test
    void providerWakeAppliesOnlyCourseCandidates() {
        recovery.receiptAvailable(new PublicationPort.ReceiptAvailable(first));
        verify(publications).applyLatestReceipt(first);

        PublicationPort.Candidate material = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL,
                UUID.randomUUID(), UUID.randomUUID(), 1, "sha256:material");
        recovery.receiptAvailable(new PublicationPort.ReceiptAvailable(material));
        verify(publications, never()).applyLatestReceipt(material);
    }

    private static PublicationPort.Candidate candidate() {
        return new PublicationPort.Candidate(PublicationPort.Kind.COURSE, UUID.randomUUID(), UUID.randomUUID(),
                1, "sha256:input");
    }
}
