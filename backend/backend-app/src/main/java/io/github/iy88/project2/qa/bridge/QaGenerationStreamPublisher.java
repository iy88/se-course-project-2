package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.rag.RagEvidence;
import io.github.iy88.project2.qa.stream.StreamBatchCredentials;
import io.github.iy88.project2.qa.stream.StreamBatchPolicy;
import io.github.iy88.project2.qa.stream.StreamEvents;
import io.github.iy88.project2.qa.stream.StreamPayloadCodec;
import io.github.iy88.project2.qa.stream.StreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Writes sources and incremental delta batches through the stream slice's transactional writer. */
public final class QaGenerationStreamPublisher {
    private static final String PART_ID_PREFIX = "qa-answer-part:";
    private final StreamWriter writer;
    private final StreamPayloadCodec codec;
    private final UUID generationId;
    private final UUID sessionId;
    private final UUID answerVersionId;
    private final UUID attemptId;
    private final long producerExecutionEpoch;
    private final Instant generationDeadline;
    private final StreamBatchPolicy policy;
    private final Clock clock;
    private long nextBatchNo;
    private boolean hasEvidence;
    private List<UUID> citations = List.of();
    private boolean publishedDelta;
    private QaPorts.PartKind pendingKind;
    private final StringBuilder pendingText = new StringBuilder();
    private int pendingItems;
    private int pendingBytes;
    private long pendingStartedAtMillis;

    public QaGenerationStreamPublisher(StreamWriter writer, UUID generationId, UUID sessionId,
            UUID answerVersionId, UUID attemptId, long producerExecutionEpoch, long committedBatchNo,
            Instant generationDeadline, StreamBatchPolicy policy, Clock clock) {
        this.writer = Objects.requireNonNull(writer, "writer");
        this.codec = new StreamPayloadCodec();
        this.generationId = Objects.requireNonNull(generationId, "generationId");
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        this.answerVersionId = Objects.requireNonNull(answerVersionId, "answerVersionId");
        this.attemptId = Objects.requireNonNull(attemptId, "attemptId");
        if (producerExecutionEpoch < 1) {
            throw new IllegalArgumentException("producerExecutionEpoch must be positive");
        }
        if (committedBatchNo < 0) {
            throw new IllegalArgumentException("committedBatchNo must not be negative");
        }
        this.producerExecutionEpoch = producerExecutionEpoch;
        this.nextBatchNo = committedBatchNo + 1;
        this.generationDeadline = generationDeadline;
        this.policy = Objects.requireNonNull(policy, "policy");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public long committedBatchNo() {
        return nextBatchNo - 1;
    }

    public void noteEvidenceBasis(boolean hasEvidence) {
        this.hasEvidence = hasEvidence;
    }

    public StreamWriter.WriteResult publishSources(List<RagEvidence> evidence) {
        List<RagEvidence> sent = evidence == null ? List.of() : List.copyOf(evidence);
        this.hasEvidence = !sent.isEmpty();
        Set<UUID> addedVersions = new LinkedHashSet<>();
        List<QaViews.CitationView> summaries = new ArrayList<>(sent.size());
        for (RagEvidence item : sent) {
            if (item == null) {
                continue;
            }
            addedVersions.add(item.materialVersionId());
            List<QaViews.LocatorView> locators = List.of(new QaViews.LocatorView(
                    item.locator().unitRef(), item.locator().start(), item.locator().end()));
            summaries.add(new QaViews.CitationView(citationId(item), answerVersionId,
                    item.materialId(), item.materialVersionId(), item.materialFileId(),
                    item.title(), "", null, locators, "AVAILABLE"));
        }
        citations = summaries.stream().map(QaViews.CitationView::citationId).toList();
        StreamEvents.Sources payload = new StreamEvents.Sources(answerVersionId, true,
                List.copyOf(addedVersions), List.of(), List.copyOf(summaries));
        return writeContent(StreamEvents.SOURCES, payload, null);
    }

    public void accept(GenerationProvider.GenerationDelta delta) {
        Objects.requireNonNull(delta, "delta");
        QaPorts.PartKind kind = partKind(delta);
        if (pendingKind != null && pendingKind != kind) {
            flush();
        }
        if (pendingKind == null) {
            pendingKind = kind;
            pendingText.setLength(0);
            pendingItems = 0;
            pendingBytes = 0;
            pendingStartedAtMillis = clock.millis();
        }
        pendingText.append(delta.text());
        pendingItems++;
        pendingBytes = Math.addExact(pendingBytes, delta.text().getBytes(StandardCharsets.UTF_8).length);
        long elapsed = Math.max(0L, clock.millis() - pendingStartedAtMillis);
        if (!publishedDelta || policy.shouldFlush(elapsed, pendingBytes, pendingItems)) {
            flush();
        }
    }

    public void flush() {
        if (pendingKind == null) {
            return;
        }
        QaPorts.PartKind kind = pendingKind;
        String text = pendingText.toString();
        pendingKind = null;
        pendingText.setLength(0);
        pendingItems = 0;
        pendingBytes = 0;
        StreamEvents.Delta payload = new StreamEvents.Delta(answerVersionId,
                UUID.nameUUIDFromBytes((PART_ID_PREFIX + answerVersionId + ":" + kind.name())
                        .getBytes(StandardCharsets.UTF_8)),
                kind.name(), text, kind == QaPorts.PartKind.MATERIAL ? citations : List.of());
        writeContent(StreamEvents.DELTA, payload, payload);
        publishedDelta = true;
    }

    private QaPorts.PartKind partKind(GenerationProvider.GenerationDelta delta) {
        if (delta.kind() == GenerationProvider.DeltaKind.REASONING_SUMMARY) {
            return QaPorts.PartKind.REASONING_SUMMARY;
        }
        return hasEvidence ? QaPorts.PartKind.MATERIAL : QaPorts.PartKind.GENERAL;
    }

    private StreamWriter.WriteResult writeContent(String eventType, Object payload,
            StreamEvents.Delta delta) {
        String json = codec.write(payload);
        String hash = sha256(eventType + "\n" + json);
        StreamBatchCredentials credentials = new StreamBatchCredentials(generationId, sessionId,
                answerVersionId, attemptId, producerExecutionEpoch, nextBatchNo, hash);
        StreamWriter.WriteResult result = delta == null
                ? writer.sources(credentials, (StreamEvents.Sources) payload)
                : writer.delta(credentials, delta);
        nextBatchNo = Math.max(nextBatchNo, result.committedBatchNo()) + 1;
        return result;
    }

    private UUID citationId(RagEvidence item) {
        return UUID.nameUUIDFromBytes(("qa-citation:" + answerVersionId + ":" + item.evidenceId())
                .getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte item : digest) {
                hex.append(Character.forDigit((item >> 4) & 0xf, 16));
                hex.append(Character.forDigit(item & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }
}
