package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationRegistration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class CourseMaintenanceIdempotencyTest {
    private static final Instant NOW = Instant.parse("2026-12-04T12:00:00Z");

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    @Test
    void exactReplayReturnsOriginalResponseWithoutDuplicateActionHistoryOrNotification() {
        UUID courseId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        CourseRepository repo = mock(CourseRepository.class);
        CourseAccountNames names = mock(CourseAccountNames.class);
        NotificationRegistration registration = mock(NotificationRegistration.class);
        CourseMaintenanceItemEntity item = item(courseId, "ASSIGNED", actorId);
        List<CourseMaintenanceTransferEntity> transfers = new ArrayList<>();
        List<Object> persisted = new ArrayList<>();
        Map<String, CourseMaintenanceCommandReceiptEntity> receipts = new HashMap<>();
        stubView(repo, names, courseId);
        when(names.eligibleMaintainer(any())).thenReturn(true);
        when(repo.isMaintainer(courseId, actorId)).thenReturn(true);
        when(repo.isMaintainer(courseId, targetId)).thenReturn(true);
        when(repo.maintenanceItem(item.id, true)).thenReturn(Optional.of(item));
        when(repo.pendingTransfer(item.id)).thenAnswer(call -> transfers.stream()
                .filter(transfer -> "PENDING".equals(transfer.status)).findFirst());
        when(repo.nextMaintenanceSeq(item.id)).thenReturn(1);
        doAnswer(call -> {
            Object value = call.getArgument(0);
            persisted.add(value);
            if (value instanceof CourseMaintenanceTransferEntity transfer) {
                transfers.add(transfer);
            } else if (value instanceof CourseMaintenanceCommandReceiptEntity receipt) {
                receipts.put(receiptKey(receipt.itemId, receipt.actorId, receipt.idempotencyKey), receipt);
            }
            return null;
        }).when(repo).persist(any());
        when(repo.maintenanceCommandReceipt(any(), any(), anyString())).thenAnswer(call ->
                Optional.ofNullable(receipts.get(receiptKey(call.getArgument(0), call.getArgument(1),
                        call.getArgument(2)))));
        CourseMaintenanceService service = new CourseMaintenanceService(repo, provider(names), provider(null),
                provider(registration), provider((ActiveAdministratorReader) null));
        CourseMaintenanceService.ActionInput input = new CourseMaintenanceService.ActionInput(
                "REQUEST_TRANSFER", 1, targetId, null, null, null);
        var actor = new CourseSupport.Actor(actorId, "TEACHER", false);

        var original = service.act(actor, item.id, "request-transfer-key", input);

        assertThat(original.revision()).isEqualTo(2);
        assertThat(original.pendingTransfer()).isNotNull();
        assertThat(original.pendingTransfer().targetAccountId()).isEqualTo(targetId);
        verify(registration, times(1)).register(any());
        int persistedAfterOriginal = persisted.size();
        UUID originalTransferId = original.pendingTransfer().transferId();
        transfers.getFirst().status = "ACCEPTED";
        CourseMaintenanceTransferEntity newer = transfer(item.id, targetId, UUID.randomUUID(), "PENDING");
        transfers.add(newer);
        item.revision = 5;
        item.progress = "newer progress";

        var replayed = service.act(actor, item.id, "request-transfer-key", input);

        assertThat(replayed.revision()).isEqualTo(5);
        assertThat(replayed.pendingTransfer().transferId()).isEqualTo(newer.id).isNotEqualTo(originalTransferId);
        assertThat(item.revision).isEqualTo(5);
        assertThat(item.progress).isEqualTo("newer progress");
        assertThat(newer.status).isEqualTo("PENDING");
        assertThat(persisted).hasSize(persistedAfterOriginal);
        verify(registration, times(1)).register(any());
    }

    @Test
    void reusingKeyWithDifferentInputFailsWithoutSideEffects() {
        UUID courseId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        CourseRepository repo = mock(CourseRepository.class);
        CourseAccountNames names = mock(CourseAccountNames.class);
        NotificationRegistration registration = mock(NotificationRegistration.class);
        CourseMaintenanceItemEntity item = item(courseId, "SHARED_POOL", null);
        List<Object> persisted = new ArrayList<>();
        Map<String, CourseMaintenanceCommandReceiptEntity> receipts = new HashMap<>();
        stubView(repo, names, courseId);
        when(names.eligibleMaintainer(any())).thenReturn(true);
        when(repo.isMaintainer(courseId, actorId)).thenReturn(true);
        when(repo.maintenanceItem(item.id, true)).thenReturn(Optional.of(item));
        when(repo.pendingTransfer(item.id)).thenReturn(Optional.empty());
        when(repo.nextMaintenanceSeq(item.id)).thenReturn(1);
        doAnswer(call -> {
            Object value = call.getArgument(0);
            persisted.add(value);
            if (value instanceof CourseMaintenanceCommandReceiptEntity receipt) {
                receipts.put(receiptKey(receipt.itemId, receipt.actorId, receipt.idempotencyKey), receipt);
            }
            return null;
        }).when(repo).persist(any());
        when(repo.maintenanceCommandReceipt(any(), any(), anyString())).thenAnswer(call ->
                Optional.ofNullable(receipts.get(receiptKey(call.getArgument(0), call.getArgument(1),
                        call.getArgument(2)))));
        CourseMaintenanceService service = new CourseMaintenanceService(repo, provider(names), provider(null),
                provider(registration), provider((ActiveAdministratorReader) null));
        var actor = new CourseSupport.Actor(actorId, "TEACHER", false);
        var claim = new CourseMaintenanceService.ActionInput("CLAIM", 1, null, null, null, null);
        service.act(actor, item.id, "shared-key", claim);
        int persistedAfterOriginal = persisted.size();

        assertThatThrownBy(() -> service.act(actor, item.id, "shared-key",
                new CourseMaintenanceService.ActionInput("CLAIM", 2, null, null, null, null)))
                .isInstanceOfSatisfying(CourseFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(409);
                    assertThat(failure.code()).isEqualTo("IDEMPOTENCY_CONFLICT");
                });
        assertThatThrownBy(() -> service.act(actor, item.id, "shared-key",
                new CourseMaintenanceService.ActionInput("UPDATE_PROGRESS", 2, null, null, "changed", null)))
                .isInstanceOfSatisfying(CourseFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(409);
                    assertThat(failure.code()).isEqualTo("IDEMPOTENCY_CONFLICT");
                });
        assertThat(item.revision).isEqualTo(2);
        assertThat(item.progress).isNull();
        assertThat(persisted).hasSize(persistedAfterOriginal);
        verify(registration, never()).register(any());
    }

    @Test
    void replayLocksItemFirstAndRequiresCurrentSourceAccess() {
        UUID courseId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        CourseRepository repo = mock(CourseRepository.class);
        CourseAccountNames names = mock(CourseAccountNames.class);
        CourseMaintenanceItemEntity item = item(courseId, "ASSIGNED", actorId);
        Map<String, CourseMaintenanceCommandReceiptEntity> receipts = new HashMap<>();
        List<String> order = new ArrayList<>();
        stubView(repo, names, courseId);
        when(names.eligibleMaintainer(any())).thenReturn(true);
        when(repo.isMaintainer(courseId, actorId)).thenReturn(true);
        when(repo.maintenanceItem(item.id, true)).thenAnswer(call -> {
            order.add("lock");
            return Optional.of(item);
        });
        when(repo.pendingTransfer(item.id)).thenReturn(Optional.empty());
        when(repo.nextMaintenanceSeq(item.id)).thenReturn(1);
        doAnswer(call -> {
            Object value = call.getArgument(0);
            if (value instanceof CourseMaintenanceCommandReceiptEntity receipt) {
                receipts.put(receiptKey(receipt.itemId, receipt.actorId, receipt.idempotencyKey), receipt);
            }
            return null;
        }).when(repo).persist(any());
        when(repo.maintenanceCommandReceipt(any(), any(), anyString())).thenAnswer(call -> {
            order.add("receipt");
            return Optional.ofNullable(receipts.get(receiptKey(call.getArgument(0), call.getArgument(1),
                    call.getArgument(2))));
        });
        CourseMaintenanceService service = new CourseMaintenanceService(repo, provider(names), provider(null),
                provider((NotificationRegistration) null), provider((ActiveAdministratorReader) null));
        var actor = new CourseSupport.Actor(actorId, "TEACHER", false);
        var input = new CourseMaintenanceService.ActionInput("UPDATE_PROGRESS", 1, null, null, "first", null);

        service.act(actor, item.id, "progress-key", input);

        assertThat(order.indexOf("lock")).isLessThan(order.indexOf("receipt"));
        when(names.eligibleMaintainer(actorId)).thenReturn(false);
        assertThatThrownBy(() -> service.act(actor, item.id, "progress-key", input))
                .isInstanceOfSatisfying(CourseFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(403);
                    assertThat(failure.code()).isEqualTo("FORBIDDEN");
                });
        verify(repo, times(1)).maintenanceCommandReceipt(eq(item.id), eq(actorId), eq("progress-key"));
    }

    @Test
    void oldTransferReplayDoesNotTouchNewerTransferAndOldIdCannotActWithNewKey() {
        UUID courseId = UUID.randomUUID();
        UUID previousOwner = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        CourseRepository repo = mock(CourseRepository.class);
        CourseAccountNames names = mock(CourseAccountNames.class);
        NotificationRegistration registration = mock(NotificationRegistration.class);
        CourseMaintenanceItemEntity item = item(courseId, "ASSIGNED", previousOwner);
        CourseMaintenanceTransferEntity oldTransfer = transfer(item.id, previousOwner, target, "PENDING");
        List<CourseMaintenanceTransferEntity> transfers = new ArrayList<>();
        transfers.add(oldTransfer);
        List<Object> persisted = new ArrayList<>();
        Map<String, CourseMaintenanceCommandReceiptEntity> receipts = new HashMap<>();
        stubView(repo, names, courseId);
        when(names.eligibleMaintainer(any())).thenReturn(true);
        when(repo.isMaintainer(courseId, target)).thenReturn(true);
        when(repo.maintenanceItem(item.id, true)).thenReturn(Optional.of(item));
        when(repo.pendingTransfer(item.id)).thenAnswer(call -> transfers.stream()
                .filter(transfer -> "PENDING".equals(transfer.status)).findFirst());
        when(repo.transfer(oldTransfer.id)).thenReturn(Optional.of(oldTransfer));
        when(repo.nextMaintenanceSeq(item.id)).thenReturn(1);
        doAnswer(call -> {
            Object value = call.getArgument(0);
            persisted.add(value);
            if (value instanceof CourseMaintenanceCommandReceiptEntity receipt) {
                receipts.put(receiptKey(receipt.itemId, receipt.actorId, receipt.idempotencyKey), receipt);
            }
            return null;
        }).when(repo).persist(any());
        when(repo.maintenanceCommandReceipt(any(), any(), anyString())).thenAnswer(call ->
                Optional.ofNullable(receipts.get(receiptKey(call.getArgument(0), call.getArgument(1),
                        call.getArgument(2)))));
        CourseMaintenanceService service = new CourseMaintenanceService(repo, provider(names), provider(null),
                provider(registration), provider((ActiveAdministratorReader) null));
        var actor = new CourseSupport.Actor(target, "TEACHER", false);
        var acceptOld = new CourseMaintenanceService.ActionInput("ACCEPT_TRANSFER", 1, null, oldTransfer.id,
                null, null);

        var original = service.act(actor, item.id, "accept-old-key", acceptOld);

        assertThat(original.revision()).isEqualTo(2);
        assertThat(original.assignee().accountId()).isEqualTo(target);
        assertThat(original.pendingTransfer()).isNull();
        int persistedAfterOriginal = persisted.size();
        CourseMaintenanceTransferEntity newer = transfer(item.id, target, UUID.randomUUID(), "PENDING");
        transfers.add(newer);
        item.revision = 3;

        var replayed = service.act(actor, item.id, "accept-old-key", acceptOld);

        assertThat(replayed.revision()).isEqualTo(3);
        assertThat(replayed.pendingTransfer().transferId()).isEqualTo(newer.id);
        assertThat(newer.status).isEqualTo("PENDING");
        assertThat(repo.pendingTransfer(item.id)).contains(newer);
        assertThat(item.revision).isEqualTo(3);
        assertThat(persisted).hasSize(persistedAfterOriginal);
        assertThatThrownBy(() -> service.act(actor, item.id, "accept-new-key",
                new CourseMaintenanceService.ActionInput("ACCEPT_TRANSFER", 3, null, oldTransfer.id, null,
                        null)))
                .isInstanceOfSatisfying(CourseFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(409);
                    assertThat(failure.code()).isEqualTo("TRANSFER_NOT_PENDING");
                });
        assertThat(newer.status).isEqualTo("PENDING");
        assertThat(item.assigneeId).isEqualTo(target);
        assertThat(item.revision).isEqualTo(3);
        assertThat(persisted).hasSize(persistedAfterOriginal);
    }

    @Test
    void fingerprintBindsActorOperationItemAndPayload() {
        UUID itemId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        UUID transferId = UUID.randomUUID();
        var input = new CourseMaintenanceService.ActionInput("UPDATE_PROGRESS", 2, targetId, transferId,
                "progress", "conclusion");
        String fingerprint = CourseMaintenanceCommandReceipts.fingerprint(itemId, actorId, input);
        assertThat(fingerprint).isEqualTo(CourseMaintenanceCommandReceipts.fingerprint(itemId, actorId,
                new CourseMaintenanceService.ActionInput("UPDATE_PROGRESS", 2, targetId, transferId,
                        "progress", "conclusion")));
        assertThat(fingerprint).isNotEqualTo(CourseMaintenanceCommandReceipts.fingerprint(UUID.randomUUID(),
                actorId, input));
        assertThat(fingerprint).isNotEqualTo(CourseMaintenanceCommandReceipts.fingerprint(itemId,
                UUID.randomUUID(), input));
        assertThat(fingerprint).isNotEqualTo(CourseMaintenanceCommandReceipts.fingerprint(itemId, actorId,
                new CourseMaintenanceService.ActionInput("COMPLETE", 2, targetId, transferId, "progress",
                        "conclusion")));
        assertThat(fingerprint).isNotEqualTo(CourseMaintenanceCommandReceipts.fingerprint(itemId, actorId,
                new CourseMaintenanceService.ActionInput("UPDATE_PROGRESS", 3, targetId, transferId,
                        "progress", "conclusion")));
        assertThat(fingerprint).isNotEqualTo(CourseMaintenanceCommandReceipts.fingerprint(itemId, actorId,
                new CourseMaintenanceService.ActionInput("UPDATE_PROGRESS", 2, UUID.randomUUID(), transferId,
                        "progress", "conclusion")));
        assertThat(fingerprint).isNotEqualTo(CourseMaintenanceCommandReceipts.fingerprint(itemId, actorId,
                new CourseMaintenanceService.ActionInput("UPDATE_PROGRESS", 2, targetId, UUID.randomUUID(),
                        "progress", "conclusion")));
        assertThat(fingerprint).isNotEqualTo(CourseMaintenanceCommandReceipts.fingerprint(itemId, actorId,
                new CourseMaintenanceService.ActionInput("UPDATE_PROGRESS", 2, targetId, transferId,
                        "other", "conclusion")));
        assertThat(fingerprint).isNotEqualTo(CourseMaintenanceCommandReceipts.fingerprint(itemId, actorId,
                new CourseMaintenanceService.ActionInput("UPDATE_PROGRESS", 2, targetId, transferId,
                        "progress", "other")));

        assertThatThrownBy(() -> CourseMaintenanceCommandReceipts.requireKey(null))
                .isInstanceOfSatisfying(CourseFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(400);
                    assertThat(failure.code()).isEqualTo("INVALID_REQUEST");
                });
        assertThatThrownBy(() -> CourseMaintenanceCommandReceipts.requireKey("  "))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_REQUEST"));
        assertThatThrownBy(() -> CourseMaintenanceCommandReceipts.requireKey("x".repeat(201)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_REQUEST"));
    }

    private static void stubView(CourseRepository repo, CourseAccountNames names, UUID courseId) {
        when(names.displayNames(anyCollection())).thenAnswer(call -> {
            Map<UUID, String> result = new HashMap<>();
            for (Object id : call.getArgument(0, java.util.Collection.class)) {
                result.put((UUID) id, "用户-" + id.toString().substring(0, 4));
            }
            return result;
        });
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.name = "课程";
        when(repo.course(courseId, false)).thenReturn(Optional.of(course));
    }

    private static CourseMaintenanceItemEntity item(UUID courseId, String disposition, UUID assigneeId) {
        CourseMaintenanceItemEntity item = new CourseMaintenanceItemEntity();
        item.id = UUID.randomUUID();
        item.courseId = courseId;
        item.sourceReviewRequestId = UUID.randomUUID();
        item.requirement = "补充内容";
        item.status = "OPEN";
        item.disposition = disposition;
        item.assigneeId = assigneeId;
        item.revision = 1;
        item.createdAt = NOW;
        item.updatedAt = NOW;
        return item;
    }

    private static CourseMaintenanceTransferEntity transfer(UUID itemId, UUID from, UUID target, String status) {
        CourseMaintenanceTransferEntity transfer = new CourseMaintenanceTransferEntity();
        transfer.id = UUID.randomUUID();
        transfer.itemId = itemId;
        transfer.fromAccountId = from;
        transfer.targetAccountId = target;
        transfer.status = status;
        transfer.requestedAt = NOW;
        return transfer;
    }

    private static String receiptKey(Object itemId, Object actorId, Object key) {
        return itemId + ":" + actorId + ":" + key;
    }
}
