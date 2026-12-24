package io.github.iy88.project2.course;

import io.github.iy88.project2.contracts.course.IndexMessageCodec;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.contracts.semantic.SemanticEventOutbox;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

/** Writes frozen course index intents and exact-scope cleanups into the transactional outbox. */
@Component
public class CourseIndexOutbox {
    static final String PRODUCER = "course";
    static final String SOURCE_TYPE = "course.publication";
    public static final OutboxRoute COURSE_SEARCH_ROUTE =
            new OutboxRoute(IndexMessageCodec.DESTINATION, IndexMessageCodec.COURSE_ROUTING_KEY);
    private static final int INITIAL_DISPATCH = 1;

    private final RuntimeStateStore runtime;
    private final OutboxStore store;
    private final IndexMessageCodec codec = new IndexMessageCodec();

    private final SemanticEventOutbox semanticEvents;

    public CourseIndexOutbox(RuntimeStateStore runtime, OutboxStore store) {
        this(runtime, store, null);
    }

    @Autowired
    public CourseIndexOutbox(RuntimeStateStore runtime, OutboxStore store,
            @Nullable SemanticEventOutbox semanticEvents) {
        this.runtime = runtime;
        this.store = store;
        this.semanticEvents = semanticEvents;
    }

    void recordVisibilityChange(UUID courseId, UUID snapshotId, Instant occurredAt) {
        if (semanticEvents != null) {
            semanticEvents.courseChanged(courseId, snapshotId.toString(), occurredAt);
        }
    }

    public UUID recordIntent(PublicationPort.Intent intent, Instant when) {
        if (intent == null || intent.candidate() == null
                || intent.candidate().kind() != PublicationPort.Kind.COURSE) {
            throw new IllegalArgumentException("Course index outbox accepts course intents only");
        }
        var routed = codec.encode(intent);
        return persist(intent.candidate(), routed, intent.candidate().candidateId(), when);
    }

    public UUID recordCleanup(PublicationPort.RetiredScope retiredScope, Instant when) {
        if (retiredScope == null || retiredScope.candidate() == null
                || retiredScope.candidate().kind() != PublicationPort.Kind.COURSE) {
            throw new IllegalArgumentException("Course cleanup outbox accepts course scopes only");
        }
        var routed = codec.encode(retiredScope);
        // Cleanup must not reuse the candidate task key of its course.search dispatch.
        UUID taskId = UUID.nameUUIDFromBytes(("course-index-cleanup:" + retiredScope.candidate().candidateId()
                + ":" + retiredScope.scope()).getBytes(StandardCharsets.UTF_8));
        return persist(retiredScope.candidate(), routed, taskId, when);
    }

    boolean recordPublishedCleanup(CoursePublicationEntity publication, Instant when) {
        if (publication == null || publication.indexScope == null || publication.indexScope.isBlank()) {
            return false;
        }
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.COURSE, publication.courseId,
                publication.contentId, publication.publicationEpoch, publication.inputDigest);
        recordCleanup(new PublicationPort.RetiredScope(candidate, publication.indexScope), when);
        return true;
    }

    public Optional<UUID> openEpoch() {
        return runtime.current()
                .filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(AsyncRuntimeState::recoveryEpoch);
    }

    private UUID persist(PublicationPort.Candidate candidate, IndexMessageCodec.RoutedPayload routed,
            UUID eventOrTaskId, Instant when) {
        UUID epoch = openEpoch().orElseThrow(CourseFailure::unavailable);
        var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK,
                IndexMessageCodec.SCHEMA_VERSION, PRODUCER, SOURCE_TYPE, candidate.subjectId(),
                candidate.publicationEpoch(), eventOrTaskId, IndexMessageCodec.DESTINATION,
                routed.routingKey(), INITIAL_DISPATCH, routed.payloadRef(), null, null);
        String dedupe = CourseSupport.digest(List.of(routed.routingKey(), routed.payloadRef()));
        return store.persist(new MessageIntent(envelope, dedupe, when));
    }
}
