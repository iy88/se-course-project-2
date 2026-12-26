package io.github.iy88.project2.qa.stream;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;

import java.util.Map;
import java.util.UUID;

/** Access, position and optional legacy page must come from the same database read. */
record SseCheckpoint(QaPorts.AccessStamp access, long sequence, QaViews.SessionSnapshot page) {
    static SseCheckpoint read(QaPorts.QaReadPort reads, UUID actorId, UUID sessionId, boolean incremental) {
        if (incremental) {
            QaPorts.StreamCursor cursor = reads.readStreamCursor(actorId, sessionId);
            return cursor == null ? null : new SseCheckpoint(cursor.access(), cursor.throughSeq(), null);
        }
        QaPorts.ConsistentSnapshot view = reads.readConsistentSnapshot(actorId, sessionId, null);
        return view == null ? null : new SseCheckpoint(view.access(), view.throughSeq(), view.snapshot());
    }

    boolean ownedBy(UUID actorId) {
        return access != null && actorId.equals(access.ownerId()) && sequence >= 0;
    }

    SseFrame frame(StreamPayloadCodec codec) {
        if (page != null) {
            return SseFrame.snapshot(sequence, codec.write(page));
        }
        String data = codec.write(Map.of("historyRevision", Long.toString(access.historyRevision())));
        return new SseFrame(Long.toString(sequence), StreamEvents.SYNC, data, null);
    }
}
