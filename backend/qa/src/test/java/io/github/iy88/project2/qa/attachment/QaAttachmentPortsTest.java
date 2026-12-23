package io.github.iy88.project2.qa.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.inOrder;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class QaAttachmentPortsTest {
    private static final UUID SESSION = UUID.fromString("00000000-0000-4000-8000-000000000010");
    private static final UUID ONE = UUID.fromString("00000000-0000-4000-8000-000000000011");
    private static final UUID TWO = UUID.fromString("00000000-0000-4000-8000-000000000012");
    private static final Instant NOW = Instant.parse("2026-12-21T04:00:00Z");
    private final QaAttachmentRepository repository = mock(QaAttachmentRepository.class);
    private final QaAttachmentObjectRepository objects = mock(QaAttachmentObjectRepository.class);
    private final QaAttachmentUploadRepository uploads = mock(QaAttachmentUploadRepository.class);
    private final QaAttachmentTasks tasks = mock(QaAttachmentTasks.class);
    private final QaAttachmentPorts ports = new QaAttachmentPorts(repository, null, null, Clock.fixed(NOW, ZoneOffset.UTC), 2, null);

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
        assertThat(ref.objectId()).isNotNull();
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

    @Test
    void lockingCarriesObjectIdAndLocksObjectsInStableOrder() {
        QaAttachmentPorts full = new QaAttachmentPorts(repository, objects, uploads, Clock.fixed(NOW, ZoneOffset.UTC), 2, tasks);
        QaAttachmentEntity one = attachment(ONE, NOW.plusSeconds(60));
        QaAttachmentEntity two = attachment(TWO, NOW.plusSeconds(60));
        QaAttachmentObjectEntity oneObject = object(one.objectId(), QaAttachmentObjectState.CONFIRMED);
        QaAttachmentObjectEntity twoObject = object(two.objectId(), QaAttachmentObjectState.CLEANUP_PENDING);
        List<UUID> orderedObjects = new ArrayList<>(List.of(one.objectId(), two.objectId()));
        orderedObjects.sort(UUID::compareTo);
        when(repository.lockOwned(SESSION, Set.of(ONE, TWO))).thenReturn(List.of(two, one));
        when(objects.lockByIds(orderedObjects)).thenReturn(List.of(twoObject, oneObject));

        var refs = full.lockConfirmedInTx(UUID.randomUUID(), SESSION, List.of(ONE, TWO));

        verify(objects).lockByIds(orderedObjects);
        assertThat(refs).extracting(ref -> ref.attachmentId()).containsExactly(ONE, TWO);
        assertThat(refs).extracting(ref -> ref.objectId()).containsExactly(one.objectId(), two.objectId());
        assertThat(refs).extracting(ref -> ref.available()).containsExactly(true, false);
    }

    @Test
    void snapshotReadIncludesObjectId() {
        QaAttachmentEntity row = attachment(ONE, NOW.plusSeconds(60));
        when(repository.findOwned(SESSION, Set.of(ONE))).thenReturn(List.of(row));

        var refs = ports.readForSnapshot(UUID.randomUUID(), SESSION, List.of(ONE));

        assertThat(refs).singleElement().satisfies(ref -> assertThat(ref.objectId()).isEqualTo(row.objectId()));
    }

    @Test
    void revokingSessionLocksUploadsThenAttachmentsThenObjects() {
        QaAttachmentPorts full = new QaAttachmentPorts(repository, objects, uploads, Clock.fixed(NOW, ZoneOffset.UTC), 2, tasks);
        UUID uploadId = UUID.fromString("00000000-0000-4000-8000-000000000031");
        UUID liveUploadObjectId = UUID.fromString("00000000-0000-4000-8000-000000000032");
        UUID confirmedUploadObjectId = UUID.fromString("00000000-0000-4000-8000-000000000033");
        QaAttachmentUploadEntity liveUpload = new QaAttachmentUploadEntity(uploadId, SESSION, UUID.randomUUID(), UUID.randomUUID(), liveUploadObjectId, 10, "a.txt", "text/plain", "SHA-256", "a".repeat(64), "spec", NOW.minusSeconds(10), NOW.minusSeconds(100));
        QaAttachmentUploadEntity confirmedUpload = new QaAttachmentUploadEntity(UUID.randomUUID(), SESSION, UUID.randomUUID(), UUID.randomUUID(), confirmedUploadObjectId, 10, "b.txt", "text/plain", "SHA-256", "b".repeat(64), "spec2", NOW.minusSeconds(10), NOW.minusSeconds(100));
        confirmedUpload.confirm(UUID.randomUUID());
        QaAttachmentEntity attachment = attachment(ONE, NOW.plusSeconds(60));
        QaAttachmentObjectEntity liveObject = object(liveUploadObjectId, QaAttachmentObjectState.ISSUED);
        QaAttachmentObjectEntity confirmedObject = object(confirmedUploadObjectId,
                QaAttachmentObjectState.CONFIRMED);
        QaAttachmentObjectEntity attachmentObject = object(attachment.objectId(),
                QaAttachmentObjectState.CONFIRMED);
        List<UUID> orderedObjects = new ArrayList<>(List.of(liveUploadObjectId, confirmedUploadObjectId,
                attachment.objectId()));
        orderedObjects.sort(UUID::compareTo);
        when(uploads.lockBySessionId(SESSION)).thenReturn(List.of(liveUpload, confirmedUpload));
        when(repository.lockBySessionId(SESSION)).thenReturn(List.of(attachment));
        when(objects.lockByIds(orderedObjects)).thenReturn(List.of(liveObject, confirmedObject,
                attachmentObject));

        full.revokeForSessionInTx(SESSION, NOW);

        InOrder order = inOrder(uploads, repository, objects);
        order.verify(uploads).lockBySessionId(SESSION);
        order.verify(repository).lockBySessionId(SESSION);
        order.verify(objects).lockByIds(orderedObjects);
        assertThat(liveObject.objectState()).isEqualTo(QaAttachmentObjectState.CLEANUP_PENDING);
        assertThat(confirmedObject.objectState()).isEqualTo(QaAttachmentObjectState.CONFIRMED);
        assertThat(attachment.expiresAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(attachment.availableAt(NOW)).isFalse();
        verify(tasks).cleanupUpload(uploadId, NOW.plus(QaAttachmentCleanup.UPLOAD_CLEANUP_GRACE));
        verify(tasks).cleanupAttachment(ONE, NOW);
    }

    @Test
    void revokingAlreadyExpiredAttachmentDoesNotRepeatCleanupIntent() {
        QaAttachmentPorts full = new QaAttachmentPorts(repository, objects, uploads, Clock.fixed(NOW, ZoneOffset.UTC), 2, tasks);
        QaAttachmentEntity expired = attachment(ONE, NOW.minusSeconds(5));
        when(uploads.lockBySessionId(SESSION)).thenReturn(List.of());
        when(repository.lockBySessionId(SESSION)).thenReturn(List.of(expired));
        when(objects.lockByIds(List.of(expired.objectId()))).thenReturn(List.of(
                object(expired.objectId(), QaAttachmentObjectState.CONFIRMED)));

        full.revokeForSessionInTx(SESSION, NOW);

        assertThat(expired.expiresAt()).isEqualTo(NOW.minusSeconds(5));
        verify(tasks, never()).cleanupAttachment(any(), any());
    }

    private static QaAttachmentEntity attachment(UUID id, Instant expiresAt) {
        return new QaAttachmentEntity(id, SESSION, UUID.randomUUID(), "notes.pdf", "application/pdf", 12, expiresAt.minusSeconds(3600), expiresAt);
    }

    private static QaAttachmentObjectEntity object(UUID objectId, QaAttachmentObjectState state) {
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(objectId, "key/" + objectId, "application/pdf", NOW.minusSeconds(3600));
        if (state == QaAttachmentObjectState.CONFIRMED) {
            object.confirm(12, "a".repeat(64), "application/pdf");
        } else if (state == QaAttachmentObjectState.CLEANUP_PENDING) {
            object.confirm(12, "a".repeat(64), "application/pdf");
            object.cleanupPending();
        } else if (state == QaAttachmentObjectState.DELETED) {
            object.confirm(12, "a".repeat(64), "application/pdf");
            object.deleted();
        }
        return object;
    }
}
