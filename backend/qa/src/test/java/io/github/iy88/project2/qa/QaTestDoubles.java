package io.github.iy88.project2.qa;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Deterministic in-memory doubles for the cross-slice QA ports. */
final class QaTestDoubles {
    private QaTestDoubles() {
    }

    static final class FakeSourceAccess implements QaPorts.SourceAccess {
        boolean unavailable;
        final List<QaPorts.OriginType> verified = Collections.synchronizedList(new ArrayList<>());

        @Override
        public QaPorts.OriginSnapshot verifyOrigin(UUID actorId, QaPorts.OriginType type,
                UUID courseId, UUID sectionId, UUID materialVersionId) {
            if (unavailable) {
                throw QaFailure.unavailable();
            }
            verified.add(type);
            return new QaPorts.OriginSnapshot(type, courseId, sectionId, materialVersionId,
                    new QaViews.TitleSnapshots("示例课程", "示例章节", "示例资料"));
        }
    }

    static final class FakeAttachments implements QaPorts.Attachments {
        private final ConcurrentMap<UUID, StoredAttachment> stored = new ConcurrentHashMap<>();
        final AtomicInteger lockCalls = new AtomicInteger();

        void add(UUID sessionId, UUID attachmentId, String filename, Instant expiresAt,
                boolean available) {
            stored.put(attachmentId, new StoredAttachment(sessionId, attachmentId, filename,
                    expiresAt, available));
        }

        void expire(UUID attachmentId) {
            stored.computeIfPresent(attachmentId, (id, item) -> new StoredAttachment(item.sessionId(),
                    item.attachmentId(), item.filename(), item.expiresAt(), false));
        }

        @Override
        public List<QaPorts.AttachmentRef> lockConfirmedInTx(UUID actorId, UUID sessionId,
                List<UUID> attachmentIds) {
            lockCalls.incrementAndGet();
            List<QaPorts.AttachmentRef> refs = new ArrayList<>();
            for (UUID id : attachmentIds) {
                StoredAttachment item = stored.get(id);
                if (item == null || !item.sessionId().equals(sessionId) || !item.available()) {
                    throw QaFailure.input("attachmentIds");
                }
                refs.add(item.ref());
            }
            return refs;
        }

        @Override
        public List<QaPorts.AttachmentRef> readForSnapshot(UUID actorId, UUID sessionId,
                Collection<UUID> attachmentIds) {
            List<QaPorts.AttachmentRef> refs = new ArrayList<>();
            for (UUID id : attachmentIds) {
                StoredAttachment item = stored.get(id);
                if (item != null && item.sessionId().equals(sessionId)) {
                    refs.add(item.ref());
                }
            }
            return refs;
        }

        private record StoredAttachment(UUID sessionId, UUID attachmentId, String filename,
                Instant expiresAt, boolean available) {
            QaPorts.AttachmentRef ref() {
                return new QaPorts.AttachmentRef(attachmentId, filename, "application/pdf", 128,
                        expiresAt, available);
            }
        }
    }

    static final class FakeDependencyAccess implements QaPorts.DependencyAccess {
        volatile QaPorts.DependencyResult result = QaPorts.DependencyResult.valid();
        volatile CountDownLatch entered;
        volatile CountDownLatch release;
        final List<List<QaPorts.MessageRef>> paths = Collections.synchronizedList(new ArrayList<>());
        final List<Set<UUID>> attachments = Collections.synchronizedList(new ArrayList<>());

        @Override
        public QaPorts.DependencyResult validate(UUID actorId, UUID sessionId,
                List<QaPorts.MessageRef> path, Set<UUID> attachmentIds) {
            paths.add(List.copyOf(path));
            attachments.add(Set.copyOf(attachmentIds));
            CountDownLatch enteredLatch = entered;
            if (enteredLatch != null) {
                enteredLatch.countDown();
            }
            CountDownLatch releaseLatch = release;
            if (releaseLatch != null) {
                try {
                    if (!releaseLatch.await(5, TimeUnit.SECONDS)) {
                        throw QaFailure.unavailable();
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw QaFailure.unavailable();
                }
            }
            return result;
        }
    }

    static final class FakeGenerationIntake implements QaPorts.GenerationIntake {
        final ConcurrentMap<String, QaPorts.GenerationHandle> byRequest = new ConcurrentHashMap<>();
        final ConcurrentMap<UUID, UUID> activeBySession = new ConcurrentHashMap<>();
        final List<QaPorts.NewGeneration> created =
                Collections.synchronizedList(new ArrayList<>());
        final Set<UUID> activeVersionIds = ConcurrentHashMap.newKeySet();
        volatile RuntimeException failNextCreate;

        @Override
        public QaPorts.GenerationHandle createInTx(QaPorts.NewGeneration generation) {
            RuntimeException failure = failNextCreate;
            if (failure != null) {
                failNextCreate = null;
                throw failure;
            }
            QaPorts.GenerationHandle handle = new QaPorts.GenerationHandle(generation.generationId(),
                    generation.questionVersionId(), generation.answerVersionId(),
                    generation.requestId(), generation.payloadHash(), generation.deadline());
            String key = generation.sessionId() + ":" + generation.requestId();
            QaPorts.GenerationHandle existing = byRequest.putIfAbsent(key, handle);
            if (existing != null) {
                return existing;
            }
            activeBySession.put(generation.sessionId(), generation.answerVersionId());
            activeVersionIds.add(generation.answerVersionId());
            created.add(generation);
            return handle;
        }

        @Override
        public Optional<QaPorts.GenerationHandle> findByRequest(UUID sessionId, UUID requestId) {
            return Optional.ofNullable(byRequest.get(sessionId + ":" + requestId));
        }

        @Override
        public boolean hasActiveInTx(UUID sessionId) {
            return activeBySession.containsKey(sessionId);
        }

        @Override
        public boolean intersectsActiveInTx(UUID sessionId, Set<UUID> versionIds) {
            UUID active = activeBySession.get(sessionId);
            return active != null && versionIds.contains(active);
        }

        List<QaPorts.NewGeneration> createdFor(UUID sessionId) {
            synchronized (created) {
                return created.stream().filter(item -> item.sessionId().equals(sessionId)).toList();
            }
        }

        void finish(UUID sessionId) {
            activeBySession.remove(sessionId);
        }
    }

    static final class FakeBudgetPrecheck implements QaPorts.BudgetPrecheck {
        volatile QaPorts.BudgetResult result = new QaPorts.BudgetResult(QaPorts.BudgetState.ALLOW,
                null);
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public QaPorts.BudgetResult precheck(UUID actorId,
                io.github.iy88.project2.core.security.access.AccessLevel accessLevel) {
            calls.incrementAndGet();
            return result;
        }
    }

    static final class FakeContextMeter implements QaPorts.ContextMeter {
        volatile QaViews.ContextUsage result = new QaViews.ContextUsage(1000L, 128000L, 120000L,
                119000L, 8000L, "EXACT");
        final List<String> pendingTexts = Collections.synchronizedList(new ArrayList<>());

        @Override
        public QaViews.ContextUsage measure(UUID sessionId, List<QaPorts.MessageRef> orderedPath,
                String pendingQuestionText, List<UUID> pendingAttachmentIds) {
            pendingTexts.add(pendingQuestionText);
            return result;
        }
    }

    static final class FakeUsageProjection implements QaPorts.UsageProjection {
        private final ConcurrentMap<UUID, QaViews.QueryTokenUsage> usage = new ConcurrentHashMap<>();

        void put(UUID answerVersionId, QaViews.QueryTokenUsage value) {
            usage.put(answerVersionId, value);
        }

        @Override
        public QaViews.QueryTokenUsage readAnswerUsage(UUID answerVersionId) {
            return usage.get(answerVersionId);
        }
    }

    static final class FakeContentReader implements QaPorts.ContentReader {
        private final ConcurrentMap<UUID, List<QaPorts.AnswerPart>> parts = new ConcurrentHashMap<>();
        private final ConcurrentMap<UUID, List<QaPorts.CitationRecord>> byAnswer =
                new ConcurrentHashMap<>();
        private final ConcurrentMap<UUID, QaPorts.CitationRecord> byCitation =
                new ConcurrentHashMap<>();

        void put(UUID answerVersionId, List<QaPorts.AnswerPart> answerParts,
                List<QaPorts.CitationRecord> citations) {
            parts.put(answerVersionId, List.copyOf(answerParts));
            byAnswer.put(answerVersionId, List.copyOf(citations));
            for (QaPorts.CitationRecord citation : citations) {
                byCitation.put(citation.citationId(), citation);
            }
        }

        @Override
        public List<QaPorts.AnswerPart> parts(UUID answerVersionId) {
            return parts.getOrDefault(answerVersionId, List.of());
        }

        @Override
        public List<QaPorts.CitationRecord> citationsByAnswer(UUID answerVersionId) {
            return byAnswer.getOrDefault(answerVersionId, List.of());
        }

        @Override
        public Optional<QaPorts.CitationRecord> citation(UUID citationId) {
            return Optional.ofNullable(byCitation.get(citationId));
        }

        @Override
        public List<QaPorts.CitationRecord> citationsByIds(Collection<UUID> citationIds) {
            List<QaPorts.CitationRecord> result = new ArrayList<>();
            for (UUID id : citationIds) {
                QaPorts.CitationRecord citation = byCitation.get(id);
                if (citation != null) {
                    result.add(citation);
                }
            }
            return result;
        }
    }

    static final class FakeEventPort implements QaPorts.QaEventPort {
        private final List<RecordedEvent> events = Collections.synchronizedList(new ArrayList<>());
        volatile QaSessionPorts ports;

        @Override
        public long appendInTx(UUID sessionId, UUID answerVersionId, String eventType, Object payload) {
            long seq = ports == null ? 0 : ports.nextStreamSeqInTx(sessionId);
            events.add(new RecordedEvent(sessionId, answerVersionId, eventType, payload, seq));
            return seq;
        }

        List<RecordedEvent> events() {
            synchronized (events) {
                return List.copyOf(events);
            }
        }

        void clear() {
            events.clear();
        }

        record RecordedEvent(UUID sessionId, UUID answerVersionId, String eventType, Object payload,
                long seq) {
        }
    }

    static final class FakeFeedbackAuthorizer implements QaPorts.FeedbackAuthorizer {
        private final Map<UUID, Set<UUID>> authorized = new ConcurrentHashMap<>();

        void allow(UUID feedbackId, UUID viewerId) {
            authorized.computeIfAbsent(feedbackId, key -> ConcurrentHashMap.newKeySet()).add(viewerId);
        }

        @Override
        public boolean canReadEvidence(UUID feedbackId, UUID viewerId) {
            return authorized.getOrDefault(feedbackId, Set.of()).contains(viewerId);
        }
    }

    static Map<String, Object> mapOf(Object... pairs) {
        Map<String, Object> result = new HashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            result.put((String) pairs[index], pairs[index + 1]);
        }
        return result;
    }
}
