package io.github.iy88.project2.material;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.runtime.RecoveryRequested;
import io.github.iy88.project2.material.review.MaterialReviews;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

class MaterialPublicationRecoveryTest {
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");

    @Test
    void recoveryEventSweepsEveryPendingApprovedCandidateEvenAfterOneFails() {
        MaterialReviews reviews = mock(MaterialReviews.class);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        when(reviews.pendingApprovedVersionIds()).thenReturn(List.of(first, second));
        doThrow(new IllegalStateException("stale receipt")).when(reviews).recoverVerifiedReceipt(first, NOW);
        var recovery = new MaterialPublicationRecovery(reviews, Clock.fixed(NOW, ZoneOffset.UTC));

        recovery.recoveryRequested(new RecoveryRequested(UUID.randomUUID()));

        verify(reviews).recoverVerifiedReceipt(first, NOW);
        verify(reviews).recoverVerifiedReceipt(second, NOW);
    }

    @Test
    void providerWakeIgnoresCourseCandidates() {
        MaterialReviews reviews = mock(MaterialReviews.class);
        PublicationPort.Candidate course = new PublicationPort.Candidate(PublicationPort.Kind.COURSE,
                UUID.randomUUID(), UUID.randomUUID(), 1, "fp");
        var recovery = new MaterialPublicationRecovery(reviews, Clock.fixed(NOW, ZoneOffset.UTC));

        recovery.receiptAvailable(new PublicationPort.ReceiptAvailable(course));

        verify(reviews, never()).applyLatestReceipt(any(PublicationPort.Candidate.class), any());
        verify(reviews, never()).pendingApprovedVersionIds();
    }

    @Test
    void wakeFailureDoesNotEscapeAndLeavesTheRecoverySweepToRetry() {
        MaterialReviews reviews = mock(MaterialReviews.class);
        PublicationPort.Candidate candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL,
                UUID.randomUUID(), UUID.randomUUID(), 1, "fp");
        doThrow(new IllegalStateException("database")).when(reviews).applyLatestReceipt(candidate, NOW);
        var recovery = new MaterialPublicationRecovery(reviews, Clock.fixed(NOW, ZoneOffset.UTC));

        recovery.receiptAvailable(new PublicationPort.ReceiptAvailable(candidate));

        verify(reviews).applyLatestReceipt(candidate, NOW);
    }

    @Test
    void springEventDispatchInvokesTheMaterialWakeImmediately() {
        MaterialReviews reviews = mock(MaterialReviews.class);
        PublicationPort.Candidate candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL,
                UUID.randomUUID(), UUID.randomUUID(), 1, "fp");
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test",
                    Map.of("APP_ROLE", "worker")));
            context.registerBean(MaterialReviews.class, () -> reviews);
            context.registerBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC));
            context.register(MaterialPublicationRecovery.class);
            context.refresh();
            context.publishEvent(new PublicationPort.ReceiptAvailable(candidate));
        }

        verify(reviews).applyLatestReceipt(candidate, NOW);
        verify(reviews, never()).pendingApprovedVersionIds();
    }

    @Test
    void springRecoveryEventDispatchesToTheMaterialSweep() {
        MaterialReviews reviews = mock(MaterialReviews.class);
        UUID version = UUID.randomUUID();
        when(reviews.pendingApprovedVersionIds()).thenReturn(List.of(version));
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test",
                    Map.of("APP_ROLE", "worker")));
            context.registerBean(MaterialReviews.class, () -> reviews);
            context.registerBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC));
            context.register(MaterialPublicationRecovery.class);
            context.refresh();
            context.publishEvent(new RecoveryRequested(UUID.randomUUID()));
        }

        verify(reviews).pendingApprovedVersionIds();
        verify(reviews).recoverVerifiedReceipt(version, NOW);
    }

    @Test
    void recoveryComponentIsRegisteredOnlyForTheWorkerRole() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test",
                    Map.of("APP_ROLE", "api")));
            context.registerBean(MaterialReviews.class, () -> mock(MaterialReviews.class));
            context.registerBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC));
            context.register(MaterialPublicationRecovery.class);
            context.refresh();
            assertThat(context.getBeansOfType(MaterialPublicationRecovery.class)).isEmpty();
        }
    }
}
