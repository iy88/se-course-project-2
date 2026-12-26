package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionRef;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts.CitationSource;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.rag.RagEvidence;
import io.github.iy88.project2.qa.stream.QaBasisChange;
import io.github.iy88.project2.qa.stream.QaBasisEntry;
import io.github.iy88.project2.qa.stream.QaCitationLocators;
import io.github.iy88.project2.qa.stream.StreamBatchCredentials;
import io.github.iy88.project2.qa.stream.StreamBatchPolicy;
import io.github.iy88.project2.qa.stream.StreamEvents;
import io.github.iy88.project2.qa.stream.StreamException;
import io.github.iy88.project2.qa.stream.StreamPayloadCodec;
import io.github.iy88.project2.qa.stream.StreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/**
 * Publishes sent sources once and raw two-channel model output through the transactional stream
 * writer. Body and thinking text are appended byte-for-character without paragraph parsing or
 * server-side rendering state. The first visible delta commits immediately; later deltas batch by
 * time, UTF-8 bytes, item count, channel switch, or final flush.
 */
public final class QaGenerationStreamPublisher {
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
    private final StringBuilder pendingText = new StringBuilder();
    private final StringBuilder contentSoFar = new StringBuilder();
    private long nextBatchNo;
    private List<QaBasisEntry> previousBasis = List.of();
    private QaBasisChange basisChange = QaBasisChange.compare(List.of(), List.of());
    private StreamWriter.WriteResult sourcesResult;
    private StreamEvents.Channel pendingChannel;
    private int pendingItems;
    private int pendingBytes;
    private long pendingStartedAtMillis;
    private boolean sourcesPublished;
    private boolean deltaPublished;

    public QaGenerationStreamPublisher(StreamWriter writer, UUID generationId, UUID sessionId,
            UUID answerVersionId, UUID attemptId, long producerExecutionEpoch, long committedBatchNo,
            Instant generationDeadline, StreamBatchPolicy policy, Clock clock,
            List<QaBasisEntry> previousBasis) {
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
        this.previousBasis = List.copyOf(previousBasis);
        this.sourcesPublished = committedBatchNo > 0;
        this.deltaPublished = committedBatchNo > 1;
    }

    public long committedBatchNo() {
        return nextBatchNo - 1;
    }

    /** Supplies the previous complete selected answer basis before sources are published. */
    public void notePreviousBasis(List<QaBasisEntry> previousBasis) {
        this.previousBasis = List.copyOf(previousBasis);
    }

    /** Basis comparison computed by the last sources publication. */
    public QaBasisChange basisChange() {
        return basisChange;
    }

    /**
     * Returns the previous complete selected assistant answer on a frozen path, or null for a
     * first question. Callers use it to load the previous answer basis before publishing sources.
     */
    public static UUID previousCompleteAnswerVersion(QaPorts.FrozenPath path) {
        if (path == null || path.orderedMessages() == null || path.orderedMessages().isEmpty()) {
            return null;
        }
        List<QaPorts.FrozenMessage> messages = path.orderedMessages();
        int currentUser = -1;
        for (int index = messages.size() - 1; index >= 0; index--) {
            QaPorts.FrozenMessage message = messages.get(index);
            if (message != null && "USER".equalsIgnoreCase(message.role())) {
                currentUser = index;
                break;
            }
        }
        for (int index = currentUser - 1; index >= 0; index--) {
            QaPorts.FrozenMessage message = messages.get(index);
            if (message != null && "ASSISTANT".equalsIgnoreCase(message.role())) {
                return message.versionId();
            }
        }
        return null;
    }

    public StreamWriter.WriteResult publishSources(List<RagEvidence> evidence, Map<CitationSource, String> fileNames) {
        return publishSources(evidence, fileNames, List.of());
    }

    public StreamWriter.WriteResult publishSources(List<RagEvidence> evidence, Map<CitationSource, String> fileNames,
            List<SectionRef> sections) {
        if (sourcesPublished) {
            return sourcesResult != null ? sourcesResult
                    : new StreamWriter.WriteResult(0, 0, committedBatchNo(), true);
        }
        List<RagEvidence> sent = evidence == null ? List.of() : List.copyOf(evidence);
        List<QaViews.CitationView> summaries = new ArrayList<>();
        List<QaBasisEntry> currentBasis = new ArrayList<>();
        int ordinal = 1;
        for (RagEvidence item : sent) {
            if (item == null) {
                continue;
            }
            String fileName = fileNames.get(new CitationSource(item.materialId(), item.materialVersionId(),
                    item.materialFileId()));
            if (fileName == null || fileName.isBlank()) {
                throw new StreamException(StreamException.Code.INVALID_REQUEST, "Citation file name is required");
            }
            QaViews.CitationView view = citationView(item, fileName, ordinal++);
            summaries.add(view);
            currentBasis.add(new QaBasisEntry(view.materialId(), view.materialVersionId()));
        }
        basisChange = QaBasisChange.compare(previousBasis, currentBasis);
        List<QaViews.BasisReplacement> replaced = basisChange.replaced().stream()
                .map(item -> new QaViews.BasisReplacement(item.materialId(),
                        item.previousVersionId(), item.currentVersionId()))
                .toList();
        StreamEvents.Sources payload = new StreamEvents.Sources(answerVersionId,
                basisChange.basisChanged(), basisChange.addedVersionIds(),
                basisChange.removedVersionIds(), summaries, replaced, sections);
        StreamWriter.WriteResult result = writeBatch(StreamEvents.SOURCES, payload,
                credentials -> writer.sources(credentials, payload));
        sourcesResult = result;
        sourcesPublished = true;
        return result;
    }

    public void accept(GenerationProvider.GenerationDelta delta) {
        Objects.requireNonNull(delta, "delta");
        if (!sourcesPublished) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "sources must commit before the first delta");
        }
        GenerationProvider.DeltaKind kind = delta.kind();
        StreamEvents.Channel channel;
        if (kind == null) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST, "delta kind is required");
        } else if (kind.isThinking()) {
            channel = StreamEvents.Channel.THINKING;
        } else if (kind.isContent()) {
            channel = StreamEvents.Channel.CONTENT;
        } else {
            throw new StreamException(StreamException.Code.INVALID_REQUEST, "unsupported delta kind");
        }
        String text = delta.text();
        if (text == null || text.isEmpty()) {
            return;
        }
        if (kind == GenerationProvider.DeltaKind.CONTENT && contentSoFar.length() > 0
                && text.contentEquals(contentSoFar)) {
            // A non-incremental final receipt must not duplicate already streamed content.
            return;
        }
        acceptChannel(channel, text);
    }

    private void acceptChannel(StreamEvents.Channel channel, String text) {
        if (pendingChannel != null && pendingChannel != channel) {
            flushPending();
        }
        if (pendingChannel == null) {
            pendingChannel = channel;
            pendingStartedAtMillis = clock.millis();
            pendingItems = 0;
            pendingBytes = 0;
        }
        pendingText.append(text);
        if (channel == StreamEvents.Channel.CONTENT) {
            contentSoFar.append(text);
        }
        pendingItems++;
        pendingBytes = Math.addExact(pendingBytes, text.getBytes(StandardCharsets.UTF_8).length);
        long elapsed = Math.max(0L, clock.millis() - pendingStartedAtMillis);
        if (!deltaPublished || policy.shouldFlush(elapsed, pendingBytes, pendingItems)) {
            flushPending();
        }
    }

    /** Flushes any pending channel text at channel/terminal boundaries. */
    public void flush() {
        if (pendingChannel != null) {
            flushPending();
        }
    }

    private void flushPending() {
        if (pendingChannel == null) {
            pendingText.setLength(0);
            pendingItems = 0;
            pendingBytes = 0;
            return;
        }
        String text = pendingText.toString();
        if (text.isEmpty()) {
            pendingChannel = null;
            pendingItems = 0;
            pendingBytes = 0;
            return;
        }
        StreamEvents.Channel channel = pendingChannel;
        StreamEvents.Delta payload = new StreamEvents.Delta(answerVersionId, channel.wireValue(), text);
        writeBatch(StreamEvents.DELTA, payload, credentials -> writer.delta(credentials, payload));
        pendingText.setLength(0);
        pendingChannel = null;
        pendingItems = 0;
        pendingBytes = 0;
        deltaPublished = true;
    }

    private StreamWriter.WriteResult writeBatch(String eventType, Object payload,
            Function<StreamBatchCredentials, StreamWriter.WriteResult> action) {
        String json = codec.write(payload);
        if (payload instanceof StreamEvents.Sources sources && sources.hasCourseEvidence()) {
            json += "\n" + codec.write(sources.sections());
        }
        String hash = sha256(eventType + "\n" + json);
        StreamBatchCredentials credentials = new StreamBatchCredentials(generationId, sessionId,
                answerVersionId, attemptId, producerExecutionEpoch, nextBatchNo, hash);
        StreamWriter.WriteResult result = action.apply(credentials);
        if (result == null) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "stream writer returned no result");
        }
        nextBatchNo = Math.max(nextBatchNo, result.committedBatchNo()) + 1;
        return result;
    }

    private QaViews.CitationView citationView(RagEvidence item, String fileName, int ordinal) {
        return new QaViews.CitationView(citationId(item), answerVersionId, item.materialId(),
                item.materialVersionId(), item.materialFileId(), item.title(), fileName, null,
                QaCitationLocators.fromRecord(item.locator()), "AVAILABLE", ordinal);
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
