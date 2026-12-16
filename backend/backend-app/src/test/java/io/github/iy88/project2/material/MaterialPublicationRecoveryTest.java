package io.github.iy88.project2.material;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.material.review.MaterialReviews;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MaterialPublicationRecoveryTest {
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");

    @Test
    void sweepsEveryPendingApprovedCandidateEvenAfterOneFails() {
        MaterialReviews reviews = mock(MaterialReviews.class);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        when(reviews.pendingApprovedVersionIds()).thenReturn(List.of(first, second));
        doThrow(new IllegalStateException("stale receipt")).when(reviews).recoverVerifiedReceipt(first, NOW);
        var recovery = new MaterialPublicationRecovery(reviews, Clock.fixed(NOW, ZoneOffset.UTC));

        recovery.recover();

        verify(reviews).recoverVerifiedReceipt(first, NOW);
        verify(reviews).recoverVerifiedReceipt(second, NOW);
    }
}
