package io.github.iy88.project2.qa.attachment;

import java.util.UUID;

/** Session write lock contract used while issuing and confirming temporary attachment tickets. */
@FunctionalInterface
public interface QaAttachmentSessionGuard {
    enum SessionWriteState {
        WRITABLE,
        ARCHIVED,
        MISSING
    }

    /** Locks the owned session in the caller transaction after attachment-domain rows are locked. */
    SessionWriteState lockOwnedForAttachmentWriteInTx(UUID actorId, UUID sessionId);
}
