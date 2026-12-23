package io.github.iy88.project2.qa.stream;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "qa_stream_batch", schema = "public")
@IdClass(StreamBatchEntity.Key.class)
class StreamBatchEntity {
    @Id
    @Column(name = "generation_id")
    private UUID generationId;

    @Id
    @Column(name = "attempt_id")
    private UUID attemptId;

    @Id
    @Column(name = "batch_no")
    private long batchNo;

    @Column(name = "producer_execution_epoch")
    private long producerExecutionEpoch;

    @Column(name = "payload_hash")
    private String payloadHash;

    @Column(name = "committed_at")
    private Instant committedAt;

    protected StreamBatchEntity() {
    }

    StreamBatchEntity(UUID generationId, UUID attemptId, long producerExecutionEpoch,
            long batchNo, String payloadHash, Instant committedAt) {
        this.generationId = generationId;
        this.attemptId = attemptId;
        this.producerExecutionEpoch = producerExecutionEpoch;
        this.batchNo = batchNo;
        this.payloadHash = payloadHash;
        this.committedAt = committedAt;
    }

    UUID generationId() {
        return generationId;
    }

    UUID attemptId() {
        return attemptId;
    }

    long producerExecutionEpoch() {
        return producerExecutionEpoch;
    }

    long batchNo() {
        return batchNo;
    }

    String payloadHash() {
        return payloadHash;
    }

    Instant committedAt() {
        return committedAt;
    }

    static class Key implements Serializable {
        private UUID generationId;
        private UUID attemptId;
        private long batchNo;

        protected Key() {
        }

        Key(UUID generationId, UUID attemptId, long batchNo) {
            this.generationId = generationId;
            this.attemptId = attemptId;
            this.batchNo = batchNo;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Key key)) {
                return false;
            }
            return batchNo == key.batchNo && java.util.Objects.equals(generationId, key.generationId)
                    && java.util.Objects.equals(attemptId, key.attemptId);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(generationId, attemptId, batchNo);
        }
    }
}
