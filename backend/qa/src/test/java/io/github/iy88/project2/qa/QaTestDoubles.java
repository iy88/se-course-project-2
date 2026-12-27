package io.github.iy88.project2.qa;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionRef;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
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

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Deterministic in-memory doubles for the cross-slice QA ports. */
final class QaTestDoubles {
    private QaTestDoubles() {
    }

    static final class FakeSourceAccess implements QaPorts.SourceAccess {
        boolean unavailable;
        volatile QaPorts.OriginSnapshot override;
        final List<QaPorts.OriginType> verified = Collections.synchronizedList(new ArrayList<>());

        @Override
        public QaPorts.OriginSnapshot verifyOrigin(UUID actorId, QaPorts.OriginType type,
                UUID courseId, UUID sectionId, UUID materialVersionId) {
            if (unavailable) {
                throw QaFailure.unavailable();
            }
            verified.add(type);
            QaPorts.OriginSnapshot forged = override;
            if (forged != null) {
                return forged;
            }
            return new QaPorts.OriginSnapshot(type, courseId, sectionId, materialVersionId, new QaViews.TitleSnapshots("示例课程", "示例章节", "示例资料"));
        }
    }

    static final class FakeAttachments implements QaPorts.Attachments {
        private final ConcurrentMap<UUID, StoredAttachment> stored = new ConcurrentHashMap<>();
        final AtomicInteger lockCalls = new AtomicInteger();
        final AtomicInteger revokeCalls = new AtomicInteger();
        volatile RuntimeException revokeFailure;
        volatile JdbcTemplate jdbc;
        volatile CountDownLatch lockEntered;
        volatile CountDownLatch lockRelease;
        volatile CountDownLatch revokeEntered;
        volatile CountDownLatch revokeRelease;

        void add(UUID sessionId, UUID attachmentId, String filename, Instant expiresAt,
                boolean available) {
            UUID objectId = UUID.randomUUID();
            stored.put(attachmentId, new StoredAttachment(sessionId, attachmentId, objectId, filename, expiresAt, available));
            JdbcTemplate db = jdbc;
            if (db != null) {
                db.update("""
                        INSERT INTO public.qa_attachment_object
                            (id, immutable_key, media_type, size_bytes, checksum, object_state, created_at)
                        VALUES (?, ?, 'application/pdf', 128, 'test-checksum', 'CONFIRMED', now())
                        ON CONFLICT (id) DO NOTHING
                        """, objectId, "test/" + objectId);
                db.update("""
                        INSERT INTO public.qa_attachment
                            (id, session_id, object_id, filename, media_type, size_bytes, stored_at, expires_at)
                        VALUES (?, ?, ?, ?, 'application/pdf', 128, now(), ?)
                        ON CONFLICT (id) DO NOTHING
                        """, attachmentId, sessionId, objectId, filename, java.sql.Timestamp.from(expiresAt));
            }
        }

        void expire(UUID attachmentId) {
            stored.computeIfPresent(attachmentId, (id, item) -> new StoredAttachment(item.sessionId(), item.attachmentId(), item.objectId(), item.filename(), item.expiresAt(), false));
        }

        @Override
        public List<QaPorts.AttachmentRef> lockConfirmedInTx(UUID actorId, UUID sessionId,
                List<UUID> attachmentIds) {
            lockCalls.incrementAndGet();
            await(lockEntered, lockRelease);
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

        @Override
        public void revokeForSessionInTx(UUID sessionId, Instant now) {
            revokeCalls.incrementAndGet();
            await(revokeEntered, revokeRelease);
            if (revokeFailure != null) {
                throw revokeFailure;
            }
            stored.replaceAll((id, item) -> item.sessionId().equals(sessionId)
                    ? new StoredAttachment(item.sessionId(), item.attachmentId(), item.objectId(), item.filename(), item.expiresAt(), false)
                    : item);
        }

        private static void await(CountDownLatch entered, CountDownLatch release) {
            if (entered != null) {
                entered.countDown();
            }
            if (release != null) {
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw QaFailure.unavailable();
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw QaFailure.unavailable();
                }
            }
        }

        private record StoredAttachment(UUID sessionId, UUID attachmentId, UUID objectId,
                String filename, Instant expiresAt, boolean available) {
            QaPorts.AttachmentRef ref() {
                return new QaPorts.AttachmentRef(attachmentId, filename, "application/pdf", 128, expiresAt, available, objectId);
            }
        }
    }

    static final class FakeDependencyAccess implements QaPorts.DependencyAccess {
        volatile QaPorts.DependencyResult result = QaPorts.DependencyResult.valid();
        volatile boolean newAttachmentStorageMissing;
        volatile CountDownLatch probeEntered;
        volatile CountDownLatch probeRelease;
        volatile CountDownLatch lockEntered;
        volatile CountDownLatch lockRelease;
        volatile CountDownLatch validateEntered;
        volatile CountDownLatch validateRelease;
        final List<QaPorts.DependencySet> probed = Collections.synchronizedList(new ArrayList<>());
        final List<QaPorts.ProbeStamp> locked = Collections.synchronizedList(new ArrayList<>());
        final List<QaPorts.ProbeStamp> validatedStamps =
                Collections.synchronizedList(new ArrayList<>());
        volatile Boolean probeInTransaction;
        volatile Boolean lockInTransaction;
        volatile Boolean validateInTransaction;
        volatile boolean useJdbcState;
        volatile JdbcTemplate jdbc;

        @Override
        public QaPorts.ProbeStamp probe(QaPorts.DependencySet dependencies) {
            probeInTransaction = TransactionSynchronizationManager.isActualTransactionActive();
            probed.add(dependencies);
            await(probeEntered, probeRelease);
            return new QaPorts.ProbeStamp("stamp:" + dependencies.sessionId(), newAttachmentStorageMissing);
        }

        @Override
        public void lockSourcesInTx(QaPorts.ProbeStamp stamp, List<UUID> currentMaterialIds) {
            lockInTransaction = TransactionSynchronizationManager.isActualTransactionActive();
            locked.add(stamp);
            await(lockEntered, lockRelease);
        }

        @Override
        public QaPorts.DependencyResult validateLockedDependenciesInTx(
                QaPorts.DependencySet dependencies, QaPorts.ProbeStamp stamp) {
            validateInTransaction = TransactionSynchronizationManager.isActualTransactionActive();
            validatedStamps.add(stamp);
            await(validateEntered, validateRelease);
            if (useJdbcState && jdbc != null) {
                Map<String, Object> row = jdbc.queryForMap(
                        "SELECT state, reason FROM qa_test_dependency_state WHERE singleton = true");
                String state = (String) row.get("state");
                if ("INVALID".equals(state)) {
                    return new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID, (String) row.get("reason"));
                }
                if ("UNAVAILABLE".equals(state)) {
                    return new QaPorts.DependencyResult(QaPorts.DependencyState.UNAVAILABLE, null);
                }
                return QaPorts.DependencyResult.valid();
            }
            return result;
        }

        private static void await(CountDownLatch entered, CountDownLatch release) {
            if (entered != null) {
                entered.countDown();
            }
            if (release != null) {
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw QaFailure.unavailable();
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw QaFailure.unavailable();
                }
            }
        }
    }

    static final class FakeGenerationIntake implements QaPorts.GenerationIntake,
            QaPorts.GenerationOptionsReader {
        final QaGenerationOptions.Policy optionsPolicy;
        final ConcurrentMap<String, QaPorts.GenerationHandle> byRequest = new ConcurrentHashMap<>();
        final ConcurrentMap<UUID, UUID> activeBySession = new ConcurrentHashMap<>();
        final List<QaPorts.NewGeneration> created =
                Collections.synchronizedList(new ArrayList<>());
        final Set<UUID> activeVersionIds = ConcurrentHashMap.newKeySet();
        volatile RuntimeException failNextCreate;

        FakeGenerationIntake() {
            this(QaGenerationOptions.Policy.dashScopeVerified());
        }

        FakeGenerationIntake(QaGenerationOptions.Policy optionsPolicy) {
            this.optionsPolicy = optionsPolicy;
        }

        @Override
        public QaPorts.GenerationHandle createInTx(QaPorts.NewGeneration generation) {
            RuntimeException failure = failNextCreate;
            if (failure != null) {
                failNextCreate = null;
                throw failure;
            }
            QaGenerationOptions.Resolved options = resolve(generation.requestedOptions());
            QaPorts.GenerationHandle handle = new QaPorts.GenerationHandle(generation.generationId(), generation.questionVersionId(), generation.answerVersionId(), generation.requestId(), generation.payloadHash(), generation.deadline(), options);
            String key = generation.sessionId() + ":" + generation.requestId();
            QaPorts.GenerationHandle existing = byRequest.putIfAbsent(key, handle);
            if (existing != null) {
                return existing;
            }
            activeBySession.put(generation.sessionId(), generation.answerVersionId());
            activeVersionIds.add(generation.answerVersionId());
            created.add(generation);
            registerRollback(generation, handle);
            return handle;
        }

        @Override
        public Optional<QaPorts.GenerationHandle> findByRequest(UUID sessionId, UUID requestId) {
            return Optional.ofNullable(byRequest.get(sessionId + ":" + requestId));
        }

        @Override
        public QaGenerationOptions.Resolved resolve(QaGenerationOptions.Request requested) {
            return QaGenerationOptions.resolve(requested, optionsPolicy);
        }

        @Override
        public Optional<QaGenerationOptions.Resolved> findResolvedByGeneration(UUID generationId) {
            return byRequest.values().stream().filter(handle -> handle.generationId().equals(generationId))
                    .findFirst().map(QaPorts.GenerationHandle::options);
        }

        @Override
        public Optional<QaViews.GenerationOptionsView> readByAnswer(UUID answerVersionId) {
            return byRequest.values().stream().filter(handle -> handle.answerVersionId().equals(answerVersionId))
                    .findFirst().map(handle -> QaGenerationOptions.view(handle.options()));
        }

        @Override
        public Map<UUID, QaViews.GenerationOptionsView> readByAnswers(Collection<UUID> answerVersionIds) {
            Map<UUID, QaViews.GenerationOptionsView> options = new HashMap<>();
            for (UUID answerVersionId : answerVersionIds) {
                readByAnswer(answerVersionId).ifPresent(view -> options.put(answerVersionId, view));
            }
            return Map.copyOf(options);
        }

        @Override
        public QaViews.GenerationCapabilitiesView capabilities() {
            return QaGenerationOptions.capabilities(optionsPolicy);
        }

        @Override
        public QaPorts.GenerationAdmission admissionInTx(UUID sessionId, UUID requestId) {
            return new QaPorts.GenerationAdmission(findByRequest(sessionId, requestId), hasActiveInTx(sessionId));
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

        private void registerRollback(QaPorts.NewGeneration generation,
                QaPorts.GenerationHandle handle) {
            if (!TransactionSynchronizationManager.isSynchronizationActive()) {
                return;
            }
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        remove(generation, handle);
                    }
                }
            });
        }

        private void remove(QaPorts.NewGeneration generation, QaPorts.GenerationHandle handle) {
            byRequest.remove(generation.sessionId() + ":" + generation.requestId(), handle);
            activeBySession.remove(generation.sessionId(), generation.answerVersionId());
            activeVersionIds.remove(generation.answerVersionId());
            created.remove(generation);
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
        volatile QaPorts.BudgetResult result = new QaPorts.BudgetResult(QaPorts.BudgetState.ALLOW, null);
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public QaPorts.BudgetResult precheck(UUID actorId,
                io.github.iy88.project2.core.security.access.AccessLevel accessLevel) {
            calls.incrementAndGet();
            return result;
        }
    }

    static final class FakeContextMeter implements QaPorts.ContextMeter {
        volatile QaViews.ContextUsage result = new QaViews.ContextUsage(1000L, 128000L, 120000L, 119000L, 8000L, "EXACT");
        volatile QaPorts.ContextPreflight preflightResult;
        final List<String> pendingTexts = Collections.synchronizedList(new ArrayList<>());

        @Override
        public QaViews.ContextUsage measure(UUID sessionId, List<QaPorts.MessageRef> orderedPath,
                String pendingQuestionText, List<UUID> pendingAttachmentIds) {
            pendingTexts.add(pendingQuestionText);
            return result;
        }

        @Override
        public QaPorts.ContextPreflight preflight(UUID sessionId, List<QaPorts.MessageRef> orderedPath,
                String pendingQuestionText, List<UUID> pendingAttachmentIds) {
            pendingTexts.add(pendingQuestionText);
            if (preflightResult != null) {
                return preflightResult;
            }
            QaViews.ContextUsage usage = result;
            if (usage == null || "UNAVAILABLE".equals(usage.countKind())) {
                return new QaPorts.ContextPreflight(QaPorts.ContextPreflightDisposition.UNAVAILABLE, usage);
            }
            return new QaPorts.ContextPreflight(QaPorts.ContextPreflightDisposition.READY, usage);
        }
    }

    static final class FakeUsageProjection implements QaPorts.UsageProjection {
        private final ConcurrentMap<UUID, QaViews.QueryTokenUsage> usage = new ConcurrentHashMap<>();

        void put(UUID answerVersionId, QaViews.QueryTokenUsage value) {
            usage.put(answerVersionId, value);
        }

        @Override
        public QaViews.QueryTokenUsage readAnswerUsage(UUID answerVersionId) {
            return usage.getOrDefault(answerVersionId, QaViews.QueryTokenUsage.unknown());
        }
    }

    static final class FakeContentReader implements QaPorts.ContentReader {
        private final ConcurrentMap<UUID, List<QaPorts.CitationRecord>> byAnswer =
                new ConcurrentHashMap<>();
        private final ConcurrentMap<UUID, QaPorts.CitationRecord> byCitation =
                new ConcurrentHashMap<>();
        private final ConcurrentMap<UUID, QaPorts.AnswerContent> contents =
                new ConcurrentHashMap<>();
        private final ConcurrentMap<UUID, List<QaPorts.CitationRecord>> sent =
                new ConcurrentHashMap<>();
        volatile JdbcTemplate jdbc;
        volatile CountDownLatch contentReadEntered;
        volatile CountDownLatch contentReadRelease;

        void put(UUID answerVersionId, String thinking, String content,
                List<QaPorts.CitationRecord> citations) {
            putContent(answerVersionId, thinking, content);
            byAnswer.put(answerVersionId, List.copyOf(citations));
            for (QaPorts.CitationRecord citation : citations) {
                byCitation.put(citation.citationId(), citation);
            }
            persistCitations(citations);
        }

        void putContent(UUID answerVersionId, String thinking, String content) {
            contents.put(answerVersionId, new QaPorts.AnswerContent(answerVersionId, thinking, content));
        }

        void putSentSources(UUID answerVersionId, List<QaPorts.CitationRecord> sources) {
            sent.put(answerVersionId, List.copyOf(sources));
            for (QaPorts.CitationRecord citation : sources) {
                byCitation.put(citation.citationId(), citation);
            }
            persistCitations(sources);
        }

        private void persistCitations(List<QaPorts.CitationRecord> citations) {
            JdbcTemplate db = jdbc;
            if (db == null || citations == null) {
                return;
            }
            for (QaPorts.CitationRecord citation : citations) {
                if (citation.materialId() == null || citation.materialVersionId() == null
                        || citation.materialFileId() == null) {
                    continue;
                }
                db.update("""
                        INSERT INTO public.material (id, name, current_maintainer_id, created_by)
                        VALUES (?, ?, ?, ?) ON CONFLICT (id) DO NOTHING
                        """, citation.materialId(), "测试资料", citation.materialId(),
                        citation.materialId());
                db.update("""
                        INSERT INTO public.material_version
                            (id, material_id, version_no, version_status, created_by)
                        VALUES (?, ?, 1, 'EDITING', ?) ON CONFLICT (id) DO NOTHING
                        """, citation.materialVersionId(), citation.materialId(),
                        citation.materialId());
                db.update("""
                        INSERT INTO public.material_file
                            (id, version_id, upload_id, file_name, media_type, size_bytes,
                             upload_status, extraction_status)
                        VALUES (?, ?, ?, ?, 'application/pdf', 128, 'CONFIRMED', 'READY')
                        ON CONFLICT (id) DO NOTHING
                        """, citation.materialFileId(), citation.materialVersionId(),
                        UUID.randomUUID(), citation.fileNameSnapshot() == null ? "file.pdf"
                                : citation.fileNameSnapshot());
                db.update("""
                        INSERT INTO public.qa_citation
                            (citation_id, answer_version_id, material_id, material_version_id,
                             material_file_id, title_snapshot, file_name_snapshot,
                             course_title_snapshot, locator_snapshot, ordinal)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, '[]'::jsonb, ?)
                        ON CONFLICT (citation_id) DO NOTHING
                        """, citation.citationId(), citation.answerVersionId(),
                        citation.materialId(), citation.materialVersionId(),
                        citation.materialFileId(), citation.titleSnapshot() == null ? "资料"
                                : citation.titleSnapshot(),
                        citation.fileNameSnapshot() == null ? "file.pdf"
                                : citation.fileNameSnapshot(),
                        citation.courseTitleSnapshot(), citation.ordinal() - 1);
            }
        }

        @Override
        public List<QaPorts.CitationRecord> citationsByAnswer(UUID answerVersionId) {
            return byAnswer.getOrDefault(answerVersionId, List.of());
        }

        @Override
        public List<SectionRef> sentCourseSources(List<UUID> ids) {
            return List.of();
        }

        @Override
        public List<QaPorts.CitationRecord> sentSources(UUID answerVersionId) {
            return sent.getOrDefault(answerVersionId,
                    byAnswer.getOrDefault(answerVersionId, List.of()));
        }

        @Override
        public QaPorts.AnswerContent readAnswerContent(UUID answerVersionId) {
            if (contentReadEntered != null) {
                contentReadEntered.countDown();
            }
            if (contentReadRelease != null) {
                try {
                    if (!contentReadRelease.await(5, TimeUnit.SECONDS)) {
                        throw QaFailure.unavailable();
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw QaFailure.unavailable();
                }
            }
            QaPorts.AnswerContent override = contents.get(answerVersionId);
            if (override != null) {
                return override;
            }
            return new QaPorts.AnswerContent(answerVersionId, null, "");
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

    static final class FakeFrozenGenerationReader implements QaPorts.FrozenGenerationReader {
        volatile JdbcTemplate jdbc;
        final ConcurrentMap<UUID, QaPorts.GenerationSnapshot> overrides =
                new ConcurrentHashMap<>();

        void override(UUID generationId, QaPorts.GenerationSnapshot snapshot) {
            overrides.put(generationId, snapshot);
        }

        @Override
        public Optional<QaPorts.GenerationSnapshot> findFrozenGeneration(UUID generationId) {
            if (generationId == null) {
                return Optional.empty();
            }
            QaPorts.GenerationSnapshot override = overrides.get(generationId);
            if (override != null) {
                return Optional.of(override);
            }
            JdbcTemplate db = jdbc;
            if (db == null) {
                return Optional.empty();
            }
            List<Map<String, Object>> rows = db.query("""
                    SELECT id, session_id, actor_id, question_version_id, answer_version_id,
                           requested_query_rewrite_enabled, effective_query_rewrite_enabled
                    FROM public.qa_generation WHERE id = ?
                    """, (rs, rowNum) -> mapOf(
                            "id", rs.getObject("id", UUID.class),
                            "session", rs.getObject("session_id", UUID.class),
                            "actor", rs.getObject("actor_id", UUID.class),
                            "question", rs.getObject("question_version_id", UUID.class),
                            "answer", rs.getObject("answer_version_id", UUID.class),
                            "requestedRewrite", rs.getBoolean("requested_query_rewrite_enabled"),
                            "effectiveRewrite", rs.getBoolean("effective_query_rewrite_enabled")),
                    generationId);
            if (rows.isEmpty()) {
                return Optional.empty();
            }
            Map<String, Object> row = rows.getFirst();
            List<QaPorts.MessageRef> refs = db.query("""
                    SELECT question_version_id, answer_version_id
                    FROM public.qa_generation_context WHERE generation_id = ? ORDER BY ordinal ASC
                    """, (rs, rowNum) -> {
                        UUID question = rs.getObject("question_version_id", UUID.class);
                        return question != null ? QaPorts.MessageRef.user(question)
                                : QaPorts.MessageRef.assistant(
                                        rs.getObject("answer_version_id", UUID.class));
                    }, generationId);
            return Optional.of(new QaPorts.GenerationSnapshot((UUID) row.get("id"), (UUID) row.get("session"), (UUID) row.get("actor"), (UUID) row.get("question"), (UUID) row.get("answer"), refs, (Boolean) row.get("requestedRewrite"), (Boolean) row.get("effectiveRewrite")));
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

    static final class FakeActivityRoute implements QaPorts.ActivityRouter {
        private static final String EVENT_EXCHANGE = "project2.event";
        private static final String ROUTE = "qa.question-accepted.statistics";

        private final int shardCount;
        final List<UUID> routed = Collections.synchronizedList(new ArrayList<>());
        volatile boolean routeAvailable = true;

        FakeActivityRoute(int shardCount) {
            if (shardCount < 1) {
                throw new IllegalArgumentException("shardCount must be positive");
            }
            this.shardCount = shardCount;
        }

        @Override
        public String destination() {
            return routeAvailable ? EVENT_EXCHANGE : null;
        }

        @Override
        public String routingKey(UUID eventId) {
            if (!routeAvailable) {
                return null;
            }
            routed.add(eventId);
            return expectedRoutingKey(eventId);
        }

        String expectedRoutingKey(UUID eventId) {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256")
                        .digest(eventId.toString().getBytes(StandardCharsets.UTF_8));
                long prefix = ((long) (digest[0] & 0xff) << 24)
                        | ((long) (digest[1] & 0xff) << 16)
                        | ((long) (digest[2] & 0xff) << 8)
                        | (digest[3] & 0xffL);
                return ROUTE + "." + (prefix % shardCount);
            } catch (NoSuchAlgorithmException failure) {
                throw new IllegalStateException("SHA-256 is unavailable", failure);
            }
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
