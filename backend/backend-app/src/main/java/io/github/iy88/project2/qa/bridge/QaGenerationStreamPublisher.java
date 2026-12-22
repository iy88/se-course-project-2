package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.rag.RagEvidence;
import io.github.iy88.project2.qa.stream.QaBasisChange;
import io.github.iy88.project2.qa.stream.QaBasisEntry;
import io.github.iy88.project2.qa.stream.QaCitationLocators;
import io.github.iy88.project2.qa.stream.QaCitationMarkdownParser;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Writes sources and incremental delta batches through the stream slice's transactional writer.
 * Body paragraphs follow the model citation protocol: a trailing independent {@code [cite:1,2]}
 * line binds that paragraph to this turn's actually sent 1-based evidence numbers. Paragraphs are
 * buffered until their boundary so the first visible delta already has its final kind and ordered
 * citations.
 */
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
    private final QaCitationMarkdownParser parser;
    private final StringBuilder pendingReasoning = new StringBuilder();
    private long nextBatchNo;
    private List<QaBasisEntry> previousBasis = List.of();
    private QaBasisChange basisChange = QaBasisChange.compare(List.of(), List.of());
    private Map<Integer, EvidenceCitation> citationsByNumber = Map.of();
    private int nextPartOrdinal;
    private boolean publishedDelta;
    private UUID reasoningPartId;
    private int pendingReasoningItems;
    private int pendingReasoningBytes;
    private long pendingReasoningStartedAtMillis;

    private record EvidenceCitation(RagEvidence evidence, QaViews.CitationView view) { }

    public QaGenerationStreamPublisher(StreamWriter writer, UUID generationId, UUID sessionId,
            UUID answerVersionId, UUID attemptId, long producerExecutionEpoch, long committedBatchNo,
            Instant generationDeadline, StreamBatchPolicy policy, Clock clock) {
        this(writer, generationId, sessionId, answerVersionId, attemptId, producerExecutionEpoch,
                committedBatchNo, generationDeadline, policy, clock, List.of());
    }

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
        this.previousBasis = copyBasis(previousBasis);
        this.parser = new QaCitationMarkdownParser(this::emitParagraph);
    }

    public long committedBatchNo() {
        return nextBatchNo - 1;
    }

    /** Retained for existing generation callers; kind is now determined only by parsed citations. */
    public void noteEvidenceBasis(boolean hasEvidence) {
        // The evidence flag is intentionally not used for classification.
    }

    /** Supplies the previous complete selected answer basis before sources are published. */
    public void notePreviousBasis(List<QaBasisEntry> previousBasis) {
        this.previousBasis = copyBasis(previousBasis);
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

    public StreamWriter.WriteResult publishSources(List<RagEvidence> evidence) {
        List<RagEvidence> sent = evidence == null ? List.of() : List.copyOf(evidence);
        Map<Integer, EvidenceCitation> indexed = new LinkedHashMap<>();
        List<QaViews.CitationView> summaries = new ArrayList<>();
        List<QaBasisEntry> currentBasis = new ArrayList<>();
        for (int index = 0; index < sent.size(); index++) {
            RagEvidence item = sent.get(index);
            if (item == null) {
                continue;
            }
            QaViews.CitationView view = citationView(item, index + 1);
            indexed.put(index + 1, new EvidenceCitation(item, view));
            summaries.add(view);
            currentBasis.add(new QaBasisEntry(view.materialId(), view.materialVersionId()));
        }
        this.citationsByNumber = Map.copyOf(indexed);
        this.basisChange = QaBasisChange.compare(previousBasis, currentBasis);
        StreamEvents.Sources payload = new StreamEvents.Sources(answerVersionId,
                basisChange.basisChanged(), basisChange.addedVersionIds(),
                basisChange.removedVersionIds(), summaries);
        return writeContent(StreamEvents.SOURCES, payload, null, List.of());
    }

    public void accept(GenerationProvider.GenerationDelta delta) {
        Objects.requireNonNull(delta, "delta");
        if (delta.kind() == GenerationProvider.DeltaKind.REASONING_SUMMARY) {
            acceptReasoning(delta.text());
            return;
        }
        if ("NOTICE".equals(delta.kind().name())) {
            acceptNotice(delta.text());
            return;
        }
        acceptText(delta.text());
    }

    /** Emits a controlled system notice segment without citation parsing or kind changes. */
    public void acceptNotice(String markdown) {
        if (markdown == null || markdown.isEmpty()) {
            return;
        }
        parser.flush();
        flushReasoning();
        reasoningPartId = null;
        emitNewPart(QaPorts.PartKind.NOTICE, markdown, List.of(), List.of());
    }

    public void flush() {
        parser.flush();
        flushReasoning();
        reasoningPartId = null;
    }

    private void acceptText(String text) {
        if (reasoningPartId != null || pendingReasoning.length() > 0) {
            flushReasoning();
            reasoningPartId = null;
        }
        parser.accept(text);
    }

    private void acceptReasoning(String text) {
        parser.flush();
        if (pendingReasoning.length() == 0) {
            pendingReasoningStartedAtMillis = clock.millis();
            pendingReasoningItems = 0;
            pendingReasoningBytes = 0;
        }
        pendingReasoning.append(text);
        pendingReasoningItems++;
        pendingReasoningBytes = Math.addExact(pendingReasoningBytes,
                text.getBytes(StandardCharsets.UTF_8).length);
        long elapsed = Math.max(0L, clock.millis() - pendingReasoningStartedAtMillis);
        if (!publishedDelta || policy.shouldFlush(elapsed, pendingReasoningBytes,
                pendingReasoningItems)) {
            flushReasoning();
        }
    }

    private void flushReasoning() {
        if (pendingReasoning.length() == 0) {
            return;
        }
        if (reasoningPartId == null) {
            reasoningPartId = partId(nextPartOrdinal++);
        }
        String text = pendingReasoning.toString();
        pendingReasoning.setLength(0);
        pendingReasoningItems = 0;
        pendingReasoningBytes = 0;
        writeDelta(reasoningPartId, QaPorts.PartKind.REASONING_SUMMARY, text, List.of(), List.of());
        publishedDelta = true;
    }

    private void emitParagraph(String markdown, List<String> citationTokens) {
        if (markdown == null || markdown.isEmpty()) {
            return;
        }
        List<QaViews.CitationView> cited = resolveCitations(citationTokens);
        List<UUID> citationIds = cited.stream().map(QaViews.CitationView::citationId).toList();
        QaPorts.PartKind kind = cited.isEmpty() ? QaPorts.PartKind.GENERAL : QaPorts.PartKind.MATERIAL;
        reasoningPartId = null;
        emitNewPart(kind, markdown, citationIds, cited);
    }

    private void emitNewPart(QaPorts.PartKind kind, String markdown, List<UUID> citationIds,
            List<QaViews.CitationView> citations) {
        UUID partId = partId(nextPartOrdinal++);
        writeDelta(partId, kind, markdown, citationIds, citations);
        publishedDelta = true;
    }

    private List<QaViews.CitationView> resolveCitations(List<String> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            return List.of();
        }
        Map<UUID, QaViews.CitationView> resolved = new LinkedHashMap<>();
        for (String token : tokens) {
            Integer number = citationNumber(token);
            if (number == null) {
                continue;
            }
            EvidenceCitation entry = citationsByNumber.get(number);
            if (entry != null) {
                resolved.putIfAbsent(entry.view().citationId(), entry.view());
            }
        }
        return List.copyOf(resolved.values());
    }

    private void writeDelta(UUID partId, QaPorts.PartKind kind, String markdown,
            List<UUID> citationIds, List<QaViews.CitationView> citations) {
        StreamEvents.Delta payload = new StreamEvents.Delta(answerVersionId, partId, kind.name(),
                markdown, citationIds);
        writeContent(StreamEvents.DELTA, payload, payload, citations);
    }

    private StreamWriter.WriteResult writeContent(String eventType, Object payload,
            StreamEvents.Delta delta, List<QaViews.CitationView> citations) {
        String json = codec.write(payload);
        String hash = sha256(eventType + "\n" + json);
        StreamBatchCredentials credentials = new StreamBatchCredentials(generationId, sessionId,
                answerVersionId, attemptId, producerExecutionEpoch, nextBatchNo, hash);
        StreamWriter.WriteResult result;
        if (delta == null) {
            result = writer.sources(credentials, (StreamEvents.Sources) payload);
        } else if (citations == null || citations.isEmpty()) {
            result = writer.delta(credentials, delta);
        } else {
            result = writer.delta(credentials, delta, citations);
        }
        nextBatchNo = Math.max(nextBatchNo, result.committedBatchNo()) + 1;
        return result;
    }

    private QaViews.CitationView citationView(RagEvidence item, int ordinal) {
        return new QaViews.CitationView(citationId(item), answerVersionId, item.materialId(),
                item.materialVersionId(), item.materialFileId(), item.title(), "", null,
                QaCitationLocators.fromRecord(item.locator()), "AVAILABLE", ordinal);
    }

    private UUID citationId(RagEvidence item) {
        return UUID.nameUUIDFromBytes(("qa-citation:" + answerVersionId + ":" + item.evidenceId())
                .getBytes(StandardCharsets.UTF_8));
    }

    private UUID partId(int ordinal) {
        return UUID.nameUUIDFromBytes((PART_ID_PREFIX + answerVersionId + ":" + ordinal)
                .getBytes(StandardCharsets.UTF_8));
    }

    private static Integer citationNumber(String token) {
        if (token == null || token.isEmpty() || token.charAt(0) == '0') {
            return null;
        }
        for (int index = 0; index < token.length(); index++) {
            if (!Character.isDigit(token.charAt(index))) {
                return null;
            }
        }
        try {
            int number = Integer.parseInt(token);
            return number > 0 ? number : null;
        } catch (NumberFormatException failure) {
            return null;
        }
    }

    private static List<QaBasisEntry> copyBasis(List<QaBasisEntry> basis) {
        if (basis == null || basis.isEmpty()) {
            return List.of();
        }
        List<QaBasisEntry> copy = new ArrayList<>(basis.size());
        for (QaBasisEntry entry : basis) {
            if (entry != null) {
                copy.add(entry);
            }
        }
        return List.copyOf(copy);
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
