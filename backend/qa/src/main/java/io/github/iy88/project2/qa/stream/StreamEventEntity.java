package io.github.iy88.project2.qa.stream;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "qa_stream_event", schema = "public")
@IdClass(StreamEventEntity.Key.class)
class StreamEventEntity {
    @Id
    @Column(name = "session_id")
    private UUID sessionId;

    @Id
    @Column(name = "seq")
    private long seq;

    @Column(name = "event_type")
    private String eventType;

    @Column(name = "answer_version_id")
    private UUID answerVersionId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "payload")
    private String payload;

    @Column(name = "created_at")
    private Instant createdAt;

    protected StreamEventEntity() {
    }

    StreamEventEntity(UUID sessionId, long seq, String eventType, UUID answerVersionId,
            String payload, Instant createdAt) {
        this.sessionId = sessionId;
        this.seq = seq;
        this.eventType = eventType;
        this.answerVersionId = answerVersionId;
        this.payload = payload;
        this.createdAt = createdAt;
    }

    UUID sessionId() {
        return sessionId;
    }

    long seq() {
        return seq;
    }

    String eventType() {
        return eventType;
    }

    UUID answerVersionId() {
        return answerVersionId;
    }

    String payload() {
        return payload;
    }

    Instant createdAt() {
        return createdAt;
    }

    static class Key implements Serializable {
        private UUID sessionId;
        private long seq;

        protected Key() {
        }

        Key(UUID sessionId, long seq) {
            this.sessionId = sessionId;
            this.seq = seq;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Key key)) {
                return false;
            }
            return seq == key.seq && java.util.Objects.equals(sessionId, key.sessionId);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(sessionId, seq);
        }
    }
}
