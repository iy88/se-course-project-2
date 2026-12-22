package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaGenerationOptions;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Transactional generation creation seam used by the session slice. The caller already holds the
 * session lock; this class writes only generation-owned rows and the initial outbox intents.
 */
public class GenerationIntake implements QaPorts.GenerationIntake {
    private static final List<GenerationState> ACTIVE_STATES =
            List.of(GenerationState.QUEUED, GenerationState.RUNNING);

    private final QaGenerationRepository generations;
    private final QaGenerationContextRepository contexts;
    private final GenerationOutbox outbox;
    private final Clock clock;
    private final QaGenerationOptions.Policy optionsPolicy;

    public GenerationIntake(QaGenerationRepository generations, QaGenerationContextRepository contexts,
            GenerationOutbox outbox, Clock clock, QaGenerationOptions.Policy optionsPolicy) {
        this.generations = Objects.requireNonNull(generations);
        this.contexts = Objects.requireNonNull(contexts);
        this.outbox = Objects.requireNonNull(outbox);
        this.clock = Objects.requireNonNull(clock);
        this.optionsPolicy = Objects.requireNonNull(optionsPolicy);
    }

    @Override
    public QaPorts.GenerationHandle createInTx(QaPorts.NewGeneration request) {
        Objects.requireNonNull(request, "request");
        validate(request);
        Optional<QaGenerationEntity> existing = generations.findBySessionIdAndRequestId(
                request.sessionId(), request.requestId());
        if (existing.isPresent()) {
            QaGenerationEntity generation = existing.get();
            if (!sameGeneration(generation, request)
                    || !sameStoredContext(generation.id(), request.orderedContext())) {
                throw new QaGenerationOptions.RequestConflictException();
            }
            return handle(generation);
        }
        QaGenerationOptions.Resolved resolved = QaGenerationOptions.resolve(
                request.requestedOptions(), optionsPolicy);
        Instant acceptedAt = clock.instant();
        QaGenerationEntity generation = QaGenerationEntity.queued(request.generationId(),
                request.sessionId(), request.questionVersionId(), request.answerVersionId(),
                request.actorId(), request.accessLevel(), request.requestId(), request.payloadHash(),
                request.deadline(), acceptedAt, resolved);
        generations.saveAndFlush(generation);
        List<QaGenerationContextEntity> rows = new ArrayList<>(request.orderedContext().size());
        int ordinal = 0;
        for (QaPorts.MessageRef reference : request.orderedContext()) {
            rows.add(toContext(generation, ordinal++, reference));
        }
        contexts.saveAllAndFlush(rows);
        outbox.dispatchGenerationInTx(generation.id(), 0, 1, acceptedAt, resolved.frozen());
        outbox.scheduleDeadlineInTx(generation.id(), generation.generationDeadline());
        return handle(generation);
    }

    @Override
    public Optional<QaPorts.GenerationHandle> findByRequest(UUID sessionId, UUID requestId) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(requestId, "requestId");
        return generations.findBySessionIdAndRequestId(sessionId, requestId).map(GenerationIntake::handle);
    }

    @Override
    public boolean hasActiveInTx(UUID sessionId) {
        Objects.requireNonNull(sessionId, "sessionId");
        return generations.countBySessionIdAndStateIn(sessionId, ACTIVE_STATES) > 0;
    }

    @Override
    public boolean intersectsActiveInTx(UUID sessionId, Set<UUID> versionIds) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(versionIds, "versionIds");
        if (versionIds.isEmpty()) {
            return false;
        }
        return generations.countIntersecting(sessionId, ACTIVE_STATES, versionIds) > 0;
    }

    private static void validate(QaPorts.NewGeneration request) {
        Objects.requireNonNull(request.generationId(), "generationId");
        Objects.requireNonNull(request.sessionId(), "sessionId");
        Objects.requireNonNull(request.actorId(), "actorId");
        Objects.requireNonNull(request.accessLevel(), "accessLevel");
        Objects.requireNonNull(request.questionVersionId(), "questionVersionId");
        Objects.requireNonNull(request.answerVersionId(), "answerVersionId");
        Objects.requireNonNull(request.requestId(), "requestId");
        Objects.requireNonNull(request.orderedContext(), "orderedContext");
        Objects.requireNonNull(request.deadline(), "deadline");
        if (request.payloadHash() == null || request.payloadHash().isBlank()) {
            throw new IllegalArgumentException("payloadHash must not be blank");
        }
        if (request.orderedContext().stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("orderedContext must not contain null refs");
        }
    }

    private static QaGenerationContextEntity toContext(QaGenerationEntity generation, int ordinal,
            QaPorts.MessageRef reference) {
        Objects.requireNonNull(reference.role(), "context role");
        Objects.requireNonNull(reference.versionId(), "context versionId");
        return switch (reference.role()) {
            case "USER" -> new QaGenerationContextEntity(generation.id(), generation.sessionId(), ordinal,
                    reference.versionId(), null);
            case "ASSISTANT" -> new QaGenerationContextEntity(generation.id(), generation.sessionId(), ordinal,
                    null, reference.versionId());
            default -> throw new IllegalArgumentException("unknown context role " + reference.role());
        };
    }

    private boolean sameStoredContext(UUID generationId, List<QaPorts.MessageRef> requested) {
        List<QaGenerationContextEntity> stored =
                contexts.findByIdGenerationIdOrderByIdOrdinalAsc(generationId);
        if (stored == null || stored.isEmpty()) {
            return requested == null || requested.isEmpty();
        }
        if (requested == null || stored.size() != requested.size()) {
            return false;
        }
        for (int index = 0; index < stored.size(); index++) {
            QaGenerationContextEntity row = stored.get(index);
            QaPorts.MessageRef ref = requested.get(index);
            if (row == null || ref == null || row.ordinal() != index || !generationId.equals(row.generationId())
                    || !Objects.equals(row.questionVersionId(),
                            "USER".equals(ref.role()) ? ref.versionId() : null)
                    || !Objects.equals(row.answerVersionId(),
                            "ASSISTANT".equals(ref.role()) ? ref.versionId() : null)) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameGeneration(QaGenerationEntity generation, QaPorts.NewGeneration request) {
        QaGenerationOptions.Resolved stored = generation.generationOptions();
        return generation.id().equals(request.generationId())
                && generation.sessionId().equals(request.sessionId())
                && generation.questionVersionId().equals(request.questionVersionId())
                && generation.answerVersionId().equals(request.answerVersionId())
                && generation.actorId().equals(request.actorId())
                && generation.accessLevel() == request.accessLevel()
                && generation.payloadHash().equals(request.payloadHash())
                && stored.requested().equals(request.requestedOptions())
                && generation.generationDeadline().equals(request.deadline());
    }

    private static QaPorts.GenerationHandle handle(QaGenerationEntity generation) {
        return new QaPorts.GenerationHandle(generation.id(), generation.questionVersionId(),
                generation.answerVersionId(), generation.requestId(), generation.payloadHash(),
                generation.generationDeadline(), generation.generationOptions());
    }
}
