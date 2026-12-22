package io.github.iy88.project2.qa.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QaAttachmentPortsTest {
    private static final UUID SESSION = UUID.fromString("00000000-0000-4000-8000-000000000010");
    private static final UUID ONE = UUID.fromString("00000000-0000-4000-8000-000000000011");
    private static final UUID TWO = UUID.fromString("00000000-0000-4000-8000-000000000012");
    private static final Instant NOW = Instant.parse("2026-12-21T04:00:00Z");
    private final QaAttachmentRepository repository = mock(QaAttachmentRepository.class);
    private final QaAttachmentPorts ports = new QaAttachmentPorts(repository,
            Clock.fixed(NOW, ZoneOffset.UTC), 2);

    @Test
    void lockingRejectsDuplicatesTooManyAndForeignOrExpiredAttachments() {
        assertThatThrownBy(() -> ports.lockConfirmedInTx(UUID.randomUUID(), SESSION, List.of(ONE, ONE)))
                .isInstanceOf(QaAttachmentFailure.class);
        assertThatThrownBy(() -> ports.lockConfirmedInTx(UUID.randomUUID(), SESSION, List.of(ONE, TWO, ONE)))
                .isInstanceOf(QaAttachmentFailure.class);
        verify(repository, never()).lockOwned(any(), anyCollection());

        when(repository.lockOwned(SESSION, Set.of(ONE, TWO))).thenReturn(List.of(
                attachment(ONE, NOW.plusSeconds(60)), attachment(TWO, NOW.minusSeconds(1))));
        var mixed = ports.lockConfirmedInTx(UUID.randomUUID(), SESSION, List.of(ONE, TWO));
        assertThat(mixed).extracting(ref -> ref.available()).containsExactly(true, false);

        when(repository.lockOwned(SESSION, Set.of(ONE))).thenReturn(List.of(attachment(ONE, NOW.plusSeconds(60))));
        var ref = ports.lockConfirmedInTx(UUID.randomUUID(), SESSION, List.of(ONE)).getFirst();
        assertThat(ref.attachmentId()).isEqualTo(ONE);
        assertThat(ref.available()).isTrue();
        assertThat(ref.filename()).isEqualTo("notes.pdf");

        when(repository.lockOwned(SESSION, Set.of(TWO))).thenReturn(List.of(attachment(TWO, NOW.minusSeconds(1))));
        assertThat(ports.lockConfirmedInTx(UUID.randomUUID(), SESSION, List.of(TWO)).getFirst().available())
                .isFalse();
    }

    @Test
    void lockingRejectsMissingAttachmentsAndPreservesRequestOrder() {
        when(repository.lockOwned(SESSION, Set.of(ONE))).thenReturn(List.of());
        assertThatThrownBy(() -> ports.lockConfirmedInTx(UUID.randomUUID(), SESSION, List.of(ONE)))
                .isInstanceOf(QaAttachmentFailure.class);

        when(repository.lockOwned(SESSION, Set.of(ONE, TWO))).thenReturn(List.of(
                attachment(TWO, NOW.plusSeconds(60)), attachment(ONE, NOW.plusSeconds(60))));
        var refs = ports.lockConfirmedInTx(UUID.randomUUID(), SESSION, List.of(ONE, TWO));
        assertThat(refs).extracting(ref -> ref.attachmentId()).containsExactly(ONE, TWO);
    }

    @Test
    void snapshotReadOmitsUnknownIdsAndUsesCurrentAvailability() {
        when(repository.findOwned(SESSION, Set.of(ONE, TWO))).thenReturn(List.of(
                attachment(ONE, NOW.minusSeconds(1))));
        var refs = ports.readForSnapshot(UUID.randomUUID(), SESSION, List.of(ONE, TWO));
        assertThat(refs).singleElement().satisfies(ref -> {
            assertThat(ref.attachmentId()).isEqualTo(ONE);
            assertThat(ref.available()).isFalse();
        });
        assertThat(ports.readForSnapshot(UUID.randomUUID(), SESSION, List.of())).isEmpty();
        assertThat(ports.lockConfirmedInTx(UUID.randomUUID(), SESSION, List.of())).isEmpty();
    }

    private static QaAttachmentEntity attachment(UUID id, Instant expiresAt) {
        return new QaAttachmentEntity(id, SESSION, UUID.randomUUID(), "notes.pdf", "application/pdf", 12,
                expiresAt.minusSeconds(3600), expiresAt);
    }
}
