package io.github.iy88.project2.qa;

import io.github.iy88.project2.qa.attachment.QaAttachmentSessionGuard;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Serializes temporary attachment writes with changes to the owning session. */
@Service
public class QaSessionAttachmentGuard implements QaAttachmentSessionGuard {
    private final QaRepository repo;

    QaSessionAttachmentGuard(QaRepository repo) {
        this.repo = repo;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public SessionWriteState lockOwnedForAttachmentWriteInTx(UUID actorId, UUID sessionId) {
        if (actorId == null || sessionId == null) {
            return SessionWriteState.MISSING;
        }
        return repo.findSessionForUpdate(sessionId)
                .filter(session -> session.ownedBy(actorId) && session.deletedAt == null)
                .map(session -> session.archivedAt == null ? SessionWriteState.WRITABLE : SessionWriteState.ARCHIVED)
                .orElse(SessionWriteState.MISSING);
    }
}
