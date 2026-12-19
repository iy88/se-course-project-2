package io.github.iy88.project2.qa.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

class RagBoundaryTest {
    private static final UUID OWNER = UUID.fromString("31000000-0000-4000-8000-000000000001");
    private static final UUID SESSION = UUID.fromString("31000000-0000-4000-8000-000000000002");
    private static final UUID ATTACHMENT =
            UUID.fromString("31000000-0000-4000-8000-000000000003");
    private static final UUID MATERIAL = UUID.fromString("31000000-0000-4000-8000-000000000004");
    private static final UUID VERSION = UUID.fromString("31000000-0000-4000-8000-000000000005");
    private static final UUID FILE = UUID.fromString("31000000-0000-4000-8000-000000000006");
    private static final UUID IMAGE_ONE =
            UUID.fromString("31000000-0000-4000-8000-000000000007");
    private static final UUID IMAGE_TWO =
            UUID.fromString("31000000-0000-4000-8000-000000000008");
    private static final UUID IMAGE_THREE =
            UUID.fromString("31000000-0000-4000-8000-000000000009");
    private static final UUID COURSE = UUID.fromString("31000000-0000-4000-8000-000000000010");
    private static final UUID SECTION = UUID.fromString("31000000-0000-4000-8000-000000000011");
    private static final Instant NOW = Instant.parse("2026-12-19T00:00:00Z");
    private static final QaViews.TitleSnapshots TITLES =
            new QaViews.TitleSnapshots("课程", "节", "资料");
    private static final RagPipeline.ModelLimits LIMITS =
            new RagPipeline.ModelLimits(10000, 9000, 1000);

    @Test
    void rejectsQueryVectorErrorsAndInvalidValues() {
        RagPipeline pipeline = new RagPipeline(query -> {
            throw new AssertionError("search must not run");
        }, new FakeMedia(), new CountingCounter());
        RagPipeline.Request request = new RagPipeline.Request(SESSION, "系统", LIMITS);
        RagPipeline.Reranker unusedReranker = (question, candidates) -> {
            throw new AssertionError("reranker must not run");
        };
        assertRagFailure(() -> pipeline.prepare(directPath("问题"), request, query -> {
            throw new IllegalStateException("embedding down");
        }, unusedReranker), RagException.QUERY_VECTOR_INVALID);
        assertRagFailure(() -> pipeline.prepare(directPath("问题"), request,
                query -> null, unusedReranker), RagException.QUERY_VECTOR_INVALID);
        assertRagFailure(() -> pipeline.prepare(directPath("问题"), request,
                query -> new float[0], unusedReranker), RagException.QUERY_VECTOR_INVALID);
        assertRagFailure(() -> pipeline.prepare(directPath("问题"), request,
                query -> new float[] {Float.NaN}, unusedReranker),
                RagException.QUERY_VECTOR_INVALID);
        assertRagFailure(() -> pipeline.prepare(directPath("问题"), request,
                query -> new float[] {Float.POSITIVE_INFINITY}, unusedReranker),
                RagException.QUERY_VECTOR_INVALID);
    }

    @Test
    void searchFailuresAndInvalidResponsesAreNotTreatedAsEmpty() {
        RagPipeline.Request request = new RagPipeline.Request(SESSION, "系统", LIMITS);
        RagPipeline.QueryEmbedder embedder = query -> new float[] {1f};
        RagPipeline.Reranker reranker = (question, candidates) -> List.of();
        RagPipeline unavailable = pipelineFor(query -> {
            throw new EvidenceSearchPort.Unavailable("EVIDENCE_DOWN", null);
        });
        assertThatThrownBy(() -> unavailable.prepare(directPath("问题"), request,
                embedder, reranker)).isInstanceOfSatisfying(RagException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(RagException.SEARCH_UNAVAILABLE);
                    assertThat(failure.getMessage()).isEqualTo("Evidence search is unavailable");
                });
        assertRagFailure(() -> pipelineFor(query -> {
            throw new IllegalStateException("search crashed");
        }).prepare(directPath("问题"), request, embedder, reranker),
                RagException.SEARCH_UNAVAILABLE);
        assertRagFailure(() -> pipelineFor(query -> null).prepare(directPath("问题"),
                request, embedder, reranker), RagException.SEARCH_UNAVAILABLE);
        assertRagFailure(() -> pipelineFor(query ->
                Arrays.asList((EvidenceSearchPort.Evidence) null)).prepare(directPath("问题"),
                request, embedder, reranker), RagException.SEARCH_UNAVAILABLE);

        List<EvidenceSearchPort.Query> searched = new ArrayList<>();
        RagPipeline pipeline = pipelineFor(query -> {
            searched.add(query);
            return List.of();
        });
        RagPipeline.Outcome outcome = pipeline.prepare(directPath("问题"),
                new RagPipeline.Request(SESSION, "系统", LIMITS,
                        new RagPipeline.Budget(20, 100, 0, 0, 0)), embedder, reranker);
        assertThat(searched).hasSize(1);
        assertThat(searched.getFirst().limit()).isEqualTo(100);
        assertThat(outcome.generalKnowledgeOnly()).isTrue();
    }

    @Test
    void deduplicatesRepeatedCandidatesWithinAndAcrossQueries() {
        List<RagPipeline.RerankCandidate> reranked = new ArrayList<>();
        EvidenceSearchPort search = query -> query.text().equals("一")
                ? List.of(evidence("e2", "二", "p=2"), evidence("e2", "二", "p=2"))
                : List.of(evidence("e1", "一", "p=1"), evidence("e2", "二", "p=2"));
        RagPipeline.Request request = new RagPipeline.Request(SESSION, "系统", LIMITS,
                List.of("一", "二"));
        RagPipeline.Outcome outcome = pipelineFor(search).prepare(directPath("原问题"), request,
                query -> new float[] {1f}, (question, candidates) -> {
                    reranked.addAll(candidates);
                    return List.of(new RagPipeline.RerankScore("e1", 0.5),
                            new RagPipeline.RerankScore("e2", 0.5));
                });
        assertThat(reranked).extracting(RagPipeline.RerankCandidate::evidenceId)
                .containsExactlyInAnyOrder("e1", "e2");
        assertThat(reranked).hasSize(2);
        assertThat(outcome.evidence()).extracting(RagEvidence::evidenceId)
                .containsExactly("e1", "e2");
    }

    @Test
    void rejectsMalformedOrDuplicateRerankScores() {
        RagPipeline pipeline = pipelineFor(query -> List.of(evidence("e1", "一", "p=1"),
                evidence("e2", "二", "p=2")));
        RagPipeline.Request request = new RagPipeline.Request(SESSION, "系统", LIMITS);
        RagPipeline.QueryEmbedder embedder = query -> new float[] {1f};
        QaPorts.FrozenPath path = directPath("问题");
        assertRagFailure(() -> pipeline.prepare(path, request, embedder, (q, candidates) -> null),
                RagException.RERANK_INVALID);
        assertRagFailure(() -> pipeline.prepare(path, request, embedder,
                (q, candidates) -> List.of(new RagPipeline.RerankScore("e1", 0.1),
                        new RagPipeline.RerankScore("e1", 0.2))), RagException.RERANK_INVALID);
        assertRagFailure(() -> pipeline.prepare(path, request, embedder,
                (q, candidates) -> Collections.singletonList(null)), RagException.RERANK_INVALID);
        assertRagFailure(() -> pipeline.prepare(path, request, embedder,
                (q, candidates) -> List.of(new RagPipeline.RerankScore(null, 0.1))),
                RagException.RERANK_INVALID);
        assertRagFailure(() -> pipeline.prepare(path, request, embedder,
                (q, candidates) -> List.of(new RagPipeline.RerankScore("e1", Double.NaN))),
                RagException.RERANK_INVALID);
        assertRagFailure(() -> pipeline.prepare(path, request, embedder,
                (q, candidates) -> List.of(new RagPipeline.RerankScore("e1",
                        Double.POSITIVE_INFINITY))), RagException.RERANK_INVALID);
    }

    @Test
    void countsMixedImageTextAtExactLimitsAndFailsClosedOnCounterProblems() {
        CountingCounter counter = new CountingCounter();
        counter.imageCount = new TokenCounter.Count(50, QaPorts.CountKind.UPPER_BOUND);
        FakeMedia media = new FakeMedia();
        media.evidence = new QaMediaPort.PreparedMedia(
                List.of(image(IMAGE_ONE, "p=1", 3)), List.of(), List.of());
        RagPipeline pipeline = new RagPipeline(searchForEvidenceWithMedia(), media, counter);
        RagPipeline.Request request = new RagPipeline.Request(SESSION, "系统",
                new RagPipeline.ModelLimits(100000, 90000, 1000),
                new RagPipeline.Budget(1, 1000, 2, 100, 100));
        RagPipeline.Reranker reranker = (question, candidates) ->
                List.of(new RagPipeline.RerankScore("e1", 1.0));
        RagPipeline.Outcome initial = pipeline.prepare(directPath("问题"), request,
                query -> new float[] {1f}, reranker);
        assertThat(initial.contextUsage().countKind()).isEqualTo("UPPER_BOUND");
        assertThat(initial.images()).hasSize(1);
        long used = initial.contextUsage().usedInputTokens();
        RagPipeline.ModelLimits exact = new RagPipeline.ModelLimits((int) used + 10,
                (int) used, 10);
        RagPipeline.Outcome atLimit = pipeline.prepare(directPath("问题"),
                new RagPipeline.Request(SESSION, "系统", exact), query -> new float[] {1f},
                reranker);
        assertThat(atLimit.contextUsage().remainingInputTokens()).isZero();
        RagPipeline.ModelLimits tooSmall = new RagPipeline.ModelLimits((int) used + 9,
                (int) used - 1, 10);
        assertRagFailure(() -> pipeline.prepare(directPath("问题"),
                new RagPipeline.Request(SESSION, "系统", tooSmall), query -> new float[] {1f},
                reranker), RagException.CONTEXT_LIMIT_EXCEEDED);

        CountingCounter imageFailure = new CountingCounter();
        imageFailure.imageFailure = true;
        assertRagFailure(() -> new RagPipeline(searchForEvidenceWithMedia(), media, imageFailure)
                .prepare(directPath("问题"), new RagPipeline.Request(SESSION, "系统", LIMITS),
                        query -> new float[] {1f}, reranker),
                RagException.CONTEXT_COUNT_UNAVAILABLE);
        CountingCounter nullImage = new CountingCounter();
        nullImage.imageCount = null;
        assertRagFailure(() -> new RagPipeline(searchForEvidenceWithMedia(), media, nullImage)
                .prepare(directPath("问题"), new RagPipeline.Request(SESSION, "系统", LIMITS),
                        query -> new float[] {1f}, reranker),
                RagException.CONTEXT_COUNT_UNAVAILABLE);
        CountingCounter overflow = new CountingCounter();
        overflow.textCount = new TokenCounter.Count(Long.MAX_VALUE, QaPorts.CountKind.EXACT);
        assertRagFailure(() -> new RagPipeline(query -> List.of(), new FakeMedia(), overflow)
                .prepare(directPath("问题"), new RagPipeline.Request(SESSION, "系统", LIMITS),
                        query -> new float[] {1f}, reranker),
                RagException.CONTEXT_COUNT_UNAVAILABLE);
    }

    @Test
    void mediaPortFailuresFailClosedAndPreserveRagFailures() {
        RagPipeline.Request request = new RagPipeline.Request(SESSION, "系统", LIMITS);
        RagPipeline.QueryEmbedder embedder = query -> new float[] {1f};
        RagPipeline.Reranker reranker = (question, candidates) ->
                List.of(new RagPipeline.RerankScore("e1", 1.0));
        FakeMedia throwing = new FakeMedia();
        throwing.evidenceFailure = new IllegalStateException("media storage down");
        assertRagFailure(() -> new RagPipeline(searchForEvidenceWithMedia(), throwing,
                new CountingCounter()).prepare(directPath("问题"), request, embedder, reranker),
                RagException.MEDIA_UNAVAILABLE);
        FakeMedia nullResult = new FakeMedia();
        nullResult.returnNullEvidence = true;
        assertRagFailure(() -> new RagPipeline(searchForEvidenceWithMedia(), nullResult,
                new CountingCounter()).prepare(directPath("问题"), request, embedder, reranker),
                RagException.MEDIA_UNAVAILABLE);
        FakeMedia explicit = new FakeMedia();
        explicit.evidenceFailure = new RagException(RagException.MEDIA_UNAVAILABLE, "denied");
        assertThatThrownBy(() -> new RagPipeline(searchForEvidenceWithMedia(), explicit,
                new CountingCounter()).prepare(directPath("问题"), request, embedder, reranker))
                .isInstanceOfSatisfying(RagException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(RagException.MEDIA_UNAVAILABLE);
                    assertThat(failure.getMessage()).isEqualTo("denied");
                });
        FakeMedia attachmentFailure = new FakeMedia();
        attachmentFailure.attachmentFailure = new IllegalStateException("attachment down");
        QaPorts.FrozenPath path = path(direct(), List.of(currentUserWithAttachment("问题")));
        assertRagFailure(() -> new RagPipeline(query -> List.of(), attachmentFailure,
                new CountingCounter()).prepare(path, request, embedder,
                        (question, candidates) -> List.of()), RagException.MEDIA_UNAVAILABLE);
    }

    @Test
    void bindsOnlySentMatchingImagesAndReportsExhaustedAttachmentBudget() {
        FakeMedia media = new FakeMedia();
        media.evidence = new QaMediaPort.PreparedMedia(List.of(
                image(IMAGE_ONE, "p=1", 3), image(IMAGE_THREE, "p=2", 4)), List.of(), List.of());
        media.attachments = new QaMediaPort.PreparedMedia(List.of(),
                List.of(new QaMediaPort.TextSegment(ATTACHMENT, "notes.txt", "不应发送")),
                List.of());
        EvidenceSearchPort search = query -> List.of(
                evidence("e1", "证据一", "p=1", VERSION, FILE,
                        List.of(mediaRef(IMAGE_ONE, "p=1"), mediaRef(IMAGE_ONE, "p=1"),
                                mediaRef(IMAGE_TWO, "p=9"))),
                evidence("e2", "证据二", "p=2", VERSION, FILE, List.of()));
        RagPipeline.Request request = new RagPipeline.Request(SESSION, "系统", LIMITS,
                new RagPipeline.Budget(2, 1000, 2, 100, 100));
        QaPorts.FrozenPath path = path(direct(), List.of(currentUserWithAttachment("问题")));
        RagPipeline.Outcome outcome = new RagPipeline(search, media, new CountingCounter())
                .prepare(path, request, query -> new float[] {1f}, (question, candidates) ->
                        List.of(new RagPipeline.RerankScore("e1", 1.0),
                                new RagPipeline.RerankScore("e2", 0.9)));
        assertThat(outcome.images()).extracting(QaMediaPort.InlineMedia::imageId)
                .containsExactly(IMAGE_ONE, IMAGE_THREE);
        assertThat(outcome.evidence()).hasSize(2);
        RagEvidence first = outcome.evidence().getFirst();
        assertThat(first.mediaRefs()).extracting(EvidenceSearchPort.MediaRef::mediaId)
                .containsExactly(IMAGE_ONE);
        RagEvidence second = outcome.evidence().get(1);
        assertThat(second.mediaRefs()).hasSize(1);
        EvidenceSearchPort.MediaRef sentRef = second.mediaRefs().getFirst();
        assertThat(sentRef.mediaId()).isEqualTo(IMAGE_THREE);
        assertThat(sentRef.materialId()).isEqualTo(MATERIAL);
        assertThat(sentRef.locator().unitRef()).isEqualTo("p=2");
        assertThat(media.attachmentCalls).isZero();
        assertThat(outcome.missingMedia()).hasSize(1);
        QaMediaPort.MissingMedia missing = outcome.missingMedia().getFirst();
        assertThat(missing.attachmentId()).isEqualTo(ATTACHMENT);
        assertThat(missing.reason()).isEqualTo("MEDIA_BUDGET_EXCEEDED");
        assertThat(outcome.messages().getLast().text()).contains("MEDIA_BUDGET_EXCEEDED")
                .doesNotContain("不应发送");
    }

    @Test
    void rejectsMalformedFrozenPaths() {
        RagPipeline pipeline = pipelineFor(query -> List.of());
        RagPipeline.Request request = new RagPipeline.Request(SESSION, "系统", LIMITS);
        RagPipeline.QueryEmbedder embedder = query -> {
            throw new AssertionError("embedding must not run");
        };
        RagPipeline.Reranker reranker = (question, candidates) -> List.of();
        assertRagFailure(() -> pipeline.prepare(null, request, embedder, reranker),
                RagException.INVALID_PATH);
        assertRagFailure(() -> pipeline.prepare(new QaPorts.FrozenPath(null, direct(), 3L,
                List.of(userMessage("问题")), Set.of(), List.of()), request, embedder, reranker),
                RagException.INVALID_PATH);
        assertRagFailure(() -> pipeline.prepare(new QaPorts.FrozenPath(OWNER, direct(), 3L,
                null, Set.of(), List.of()), request, embedder, reranker),
                RagException.INVALID_PATH);
        assertRagFailure(() -> pipeline.prepare(path(direct(), List.of()), request,
                embedder, reranker), RagException.INVALID_PATH);
        assertRagFailure(() -> pipeline.prepare(path(direct(), List.of(new QaPorts.FrozenMessage(
                "ASSISTANT", UUID.randomUUID(), "回答", List.of()))), request, embedder, reranker),
                RagException.INVALID_PATH);
        assertRagFailure(() -> pipeline.prepare(path(direct(), List.of(
                new QaPorts.FrozenMessage("SYSTEM", UUID.randomUUID(), "系统", List.of()),
                userMessage("问题"))), request, embedder, reranker), RagException.INVALID_PATH);
    }

    @Test
    void rejectsMissingOriginIdentityAndScopeRequirements() {
        RagPipeline pipeline = pipelineFor(query -> List.of());
        RagPipeline.Request request = new RagPipeline.Request(SESSION, "系统", LIMITS);
        RagPipeline.QueryEmbedder embedder = query -> {
            throw new AssertionError("embedding must not run");
        };
        RagPipeline.Reranker reranker = (question, candidates) -> List.of();
        List<QaPorts.FrozenMessage> messages = List.of(userMessage("问题"));
        assertRagFailure(() -> pipeline.prepare(path(null, messages), request,
                embedder, reranker), RagException.INVALID_PATH);
        assertRagFailure(() -> pipeline.prepare(path(new QaPorts.OriginSnapshot(null, null, null,
                null, TITLES), messages), request, embedder, reranker), RagException.INVALID_PATH);
        assertRagFailure(() -> pipeline.prepare(path(new QaPorts.OriginSnapshot(
                QaPorts.OriginType.COURSE, null, null, null, TITLES), messages), request,
                embedder, reranker), RagException.INVALID_PATH);
        assertRagFailure(() -> pipeline.prepare(path(new QaPorts.OriginSnapshot(
                QaPorts.OriginType.SECTION, COURSE, null, null, TITLES), messages), request,
                embedder, reranker), RagException.INVALID_PATH);
        assertRagFailure(() -> pipeline.prepare(path(new QaPorts.OriginSnapshot(
                QaPorts.OriginType.MATERIAL, COURSE, null, null, TITLES), messages), request,
                embedder, reranker), RagException.INVALID_PATH);
        assertRagFailure(() -> RagPipeline.currentQuestion(null), RagException.INVALID_PATH);
        assertRagFailure(() -> pipeline.generationRevalidation(path(null, messages), List.of()),
                RagException.INVALID_PATH);
    }

    @Test
    void mapsCourseSectionAndMaterialOriginsToScopes() {
        assertScope(new QaPorts.OriginSnapshot(QaPorts.OriginType.COURSE, COURSE, null, null,
                TITLES), new EvidenceSearchPort.Scope(COURSE, null, null));
        assertScope(new QaPorts.OriginSnapshot(QaPorts.OriginType.SECTION, COURSE, SECTION, null,
                TITLES), new EvidenceSearchPort.Scope(COURSE, SECTION, null));
        assertScope(new QaPorts.OriginSnapshot(QaPorts.OriginType.MATERIAL, COURSE, SECTION,
                VERSION, TITLES), new EvidenceSearchPort.Scope(COURSE, SECTION, VERSION));
        assertScope(new QaPorts.OriginSnapshot(QaPorts.OriginType.MATERIAL, null, null, VERSION,
                TITLES), new EvidenceSearchPort.Scope(null, null, VERSION));
    }

    @Test
    void evidenceLocksDelegateAndDefaultContractFailsClosed() {
        List<EvidenceSearchPort.Revalidation> locked = new ArrayList<>();
        List<EvidenceSearchPort.Revalidation> validated = new ArrayList<>();
        EvidenceSearchPort search = new EvidenceSearchPort() {
            @Override
            public List<EvidenceSearchPort.Evidence> search(EvidenceSearchPort.Query query) {
                return List.of();
            }

            @Override
            public ValidationResult lockEvidenceInTx(Revalidation request) {
                locked.add(request);
                return ValidationResult.invalid("evidence changed");
            }

            @Override
            public ValidationResult validateLockedEvidenceInTx(Revalidation request) {
                validated.add(request);
                return ValidationResult.unavailable("database down");
            }
        };
        RagPipeline pipeline = new RagPipeline(search, new FakeMedia(), new CountingCounter());
        EvidenceSearchPort.Revalidation request = new EvidenceSearchPort.Revalidation(
                EvidenceSearchPort.Scope.all(), List.of(evidence("e1", "证据", "p=1")));
        EvidenceSearchPort.ValidationResult lockResult = pipeline.lockEvidenceInTx(request);
        assertThat(lockResult.state()).isEqualTo(EvidenceSearchPort.ValidationState.INVALID);
        assertThat(lockResult.reason()).isEqualTo("evidence changed");
        assertThat(lockResult.isValid()).isFalse();
        assertThat(locked).containsExactly(request);
        EvidenceSearchPort.ValidationResult validateResult =
                pipeline.validateLockedEvidenceInTx(request);
        assertThat(validateResult.state()).isEqualTo(EvidenceSearchPort.ValidationState.UNAVAILABLE);
        assertThat(validateResult.reason()).isEqualTo("database down");
        assertThat(validated).containsExactly(request);

        EvidenceSearchPort defaults = query -> List.of();
        assertThat(defaults.lockEvidenceInTx(null).state())
                .isEqualTo(EvidenceSearchPort.ValidationState.UNAVAILABLE);
        assertThat(defaults.validateLockedEvidenceInTx(null).state())
                .isEqualTo(EvidenceSearchPort.ValidationState.UNAVAILABLE);
        assertThat(defaults.lockEvidenceInTx(EvidenceSearchPort.Revalidation.empty(
                EvidenceSearchPort.Scope.all())).isValid()).isTrue();
        assertThat(defaults.validateLockedEvidenceInTx(EvidenceSearchPort.Revalidation.empty(
                EvidenceSearchPort.Scope.all())).isValid()).isTrue();
        assertThat(defaults.lockEvidenceInTx(request).state())
                .isEqualTo(EvidenceSearchPort.ValidationState.UNAVAILABLE);
        assertThat(defaults.validateLockedEvidenceInTx(request).state())
                .isEqualTo(EvidenceSearchPort.ValidationState.UNAVAILABLE);
    }

    @Test
    void rerankGateRejectionBlocksRerankerAndMedia() {
        AtomicBoolean rerankerCalled = new AtomicBoolean();
        AtomicBoolean gateCalled = new AtomicBoolean();
        FakeMedia media = new FakeMedia();
        EvidenceSearchPort search = query -> List.of(evidence("e1", "证据", "p=1",
                List.of(mediaRef(IMAGE_ONE, "p=1"))));
        RagPipeline pipeline = new RagPipeline(search, media, new CountingCounter());
        RagPipeline.Request request = new RagPipeline.Request(SESSION, "系统", LIMITS);
        assertThatThrownBy(() -> pipeline.prepare(directPath("问题"), request,
                query -> new float[] {1f}, (question, candidates) -> {
                    rerankerCalled.set(true);
                    return List.of();
                }, check -> {
                    gateCalled.set(true);
                    assertThat(check.evidence()).hasSize(1);
                    throw new IllegalStateException("authorization denied");
                })).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("authorization denied");
        assertThat(gateCalled).isTrue();
        assertThat(rerankerCalled).isFalse();
        assertThat(media.evidenceCalls).isZero();
        assertThat(media.attachmentCalls).isZero();

        AtomicBoolean emptyGateCalled = new AtomicBoolean();
        RagPipeline empty = new RagPipeline(query -> List.of(), media, new CountingCounter());
        RagPipeline.Outcome outcome = empty.prepare(directPath("问题"), request,
                query -> new float[] {1f}, (question, candidates) -> List.of(),
                check -> emptyGateCalled.set(true));
        assertThat(emptyGateCalled).isFalse();
        assertThat(outcome.generalKnowledgeOnly()).isTrue();
    }

    @Test
    void validatesSearchPortLocatorsMediaRefsAndQueries() {
        assertThatThrownBy(() -> new EvidenceSearchPort.Locator("p=1", -1, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceSearchPort.Locator("p=1", 0, -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceSearchPort.Locator("p=1", 2, 1))
                .isInstanceOf(IllegalArgumentException.class);
        EvidenceSearchPort.Locator locator = new EvidenceSearchPort.Locator("p=1", 0, 1);
        assertThatThrownBy(() -> new EvidenceSearchPort.MediaRef(MATERIAL, VERSION, FILE, null,
                "image/png", locator)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceSearchPort.MediaRef(MATERIAL, VERSION, FILE,
                IMAGE_ONE, " ", locator)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new EvidenceSearchPort.MediaRef(MATERIAL, VERSION, FILE, IMAGE_ONE,
                "image/png", locator).mediaId()).isEqualTo(IMAGE_ONE);
        float[] vector = {1f, 2f};
        EvidenceSearchPort.Query query = new EvidenceSearchPort.Query("文本", vector,
                EvidenceSearchPort.Scope.all(), 100);
        vector[0] = 9f;
        assertThat(query.queryVector()).containsExactly(1f, 2f);
        float[] copy = query.queryVector();
        copy[1] = 9f;
        assertThat(query.queryVector()).containsExactly(1f, 2f);
        assertThatThrownBy(() -> new EvidenceSearchPort.Query(" ", new float[] {1f},
                EvidenceSearchPort.Scope.all(), 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceSearchPort.Query("文本", new float[0],
                EvidenceSearchPort.Scope.all(), 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceSearchPort.Query("文本", new float[] {1f},
                null, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceSearchPort.Query("文本", new float[] {1f},
                EvidenceSearchPort.Scope.all(), 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceSearchPort.Query("文本", new float[] {1f},
                EvidenceSearchPort.Scope.all(), 101)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void validatesEvidenceValidationAndRevalidationContracts() {
        EvidenceSearchPort.Locator locator = new EvidenceSearchPort.Locator("p=1", 0, 1);
        assertThatThrownBy(() -> new EvidenceSearchPort.Evidence(" ", MATERIAL, VERSION, FILE,
                "chunk", "scope", "gen", 1L, 1L, locator, "text", List.of(), 1, "title"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceSearchPort.Evidence("e1", null, VERSION, FILE,
                "chunk", "scope", "gen", 1L, 1L, locator, "text", List.of(), 1, "title"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceSearchPort.Evidence("e1", MATERIAL, null, FILE,
                "chunk", "scope", "gen", 1L, 1L, locator, "text", List.of(), 1, "title"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceSearchPort.Evidence("e1", MATERIAL, VERSION, FILE,
                " ", "scope", "gen", 1L, 1L, locator, "text", List.of(), 1, "title"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceSearchPort.Evidence("e1", MATERIAL, VERSION, FILE,
                "chunk", " ", "gen", 1L, 1L, locator, "text", List.of(), 1, "title"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceSearchPort.Evidence("e1", MATERIAL, VERSION, FILE,
                "chunk", "scope", " ", 1L, 1L, locator, "text", List.of(), 1, "title"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceSearchPort.Evidence("e1", MATERIAL, VERSION, FILE,
                "chunk", "scope", "gen", 1L, 1L, null, "text", List.of(), 1, "title"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceSearchPort.Evidence("e1", MATERIAL, VERSION, FILE,
                "chunk", "scope", "gen", 1L, 1L, locator, null, List.of(), 1, "title"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceSearchPort.Evidence("e1", MATERIAL, VERSION, FILE,
                "chunk", "scope", "gen", 1L, 1L, locator, "text", List.of(), 0, "title"))
                .isInstanceOf(IllegalArgumentException.class);
        EvidenceSearchPort.Evidence normalized = new EvidenceSearchPort.Evidence("e1", MATERIAL,
                VERSION, FILE, "chunk", "scope", "gen", 1L, 1L, locator, "text", null, 1, null);
        assertThat(normalized.mediaRefs()).isEmpty();
        assertThat(normalized.title()).isEmpty();
        assertThatThrownBy(() -> new EvidenceSearchPort.ValidationResult(null, "reason"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(EvidenceSearchPort.ValidationResult.valid().isValid()).isTrue();
        assertThat(EvidenceSearchPort.ValidationResult.invalid("stale").state())
                .isEqualTo(EvidenceSearchPort.ValidationState.INVALID);
        assertThat(EvidenceSearchPort.ValidationResult.invalid("stale").isValid()).isFalse();
        assertThat(EvidenceSearchPort.ValidationResult.unavailable("down").state())
                .isEqualTo(EvidenceSearchPort.ValidationState.UNAVAILABLE);
        assertThatThrownBy(() -> new EvidenceSearchPort.Revalidation(null, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        EvidenceSearchPort.Revalidation empty = EvidenceSearchPort.Revalidation.empty(
                EvidenceSearchPort.Scope.all());
        assertThat(empty.evidence()).isEmpty();
        assertThat(new EvidenceSearchPort.Revalidation(EvidenceSearchPort.Scope.all(), null)
                .evidence()).isEmpty();
        List<EvidenceSearchPort.Evidence> mutable = new ArrayList<>();
        mutable.add(normalized);
        EvidenceSearchPort.Revalidation copied = new EvidenceSearchPort.Revalidation(
                EvidenceSearchPort.Scope.all(), mutable);
        mutable.clear();
        assertThat(copied.evidence()).containsExactly(normalized);
        Throwable cause = new IllegalStateException("root");
        EvidenceSearchPort.Unavailable unavailable = new EvidenceSearchPort.Unavailable(
                "EVIDENCE_DOWN", "down", cause);
        assertThat(unavailable.code()).isEqualTo("EVIDENCE_DOWN");
        assertThat(unavailable).hasMessage("down").hasCause(cause);
        assertThatThrownBy(() -> new TokenCounter.Count(-1, QaPorts.CountKind.EXACT))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TokenCounter.Count(1, QaPorts.CountKind.UNAVAILABLE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TokenCounter.Count(1, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new TokenCounter.Count(1, QaPorts.CountKind.EXACT).kind())
                .isEqualTo(QaPorts.CountKind.EXACT);
    }

    @Test
    void validatesRequestModelLimitAndBudgetContracts() {
        assertThat(RagPipeline.Budget.defaults()).isEqualTo(new RagPipeline.Budget(4, 4000, 8,
                5L * 1024 * 1024, 12L * 1024 * 1024));
        assertThatThrownBy(() -> new RagPipeline.Budget(0, 100, 0, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RagPipeline.Budget(21, 100, 0, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RagPipeline.Budget(1, 0, 0, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RagPipeline.Budget(1, 100, -1, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RagPipeline.Budget(1, 100, 0, -1, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RagPipeline.Budget(1, 100, 0, 0, -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RagPipeline.ModelLimits(0, 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RagPipeline.ModelLimits(10, 0, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RagPipeline.ModelLimits(10, 10, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RagPipeline.ModelLimits(10, 10, 11))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RagPipeline.Request(null, "系统", LIMITS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RagPipeline.Request(SESSION, null, LIMITS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RagPipeline.Request(SESSION, "系统", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RagPipeline.Request(SESSION, "系统", LIMITS,
                null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RagPipeline.Request(SESSION, "系统", LIMITS,
                Arrays.asList("有效", null))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RagPipeline.Request(SESSION, "系统", LIMITS,
                List.of("有效", " "))).isInstanceOf(IllegalArgumentException.class);
        RagPipeline.Request defaults = new RagPipeline.Request(SESSION, "系统", LIMITS);
        assertThat(defaults.retrievalQueries()).isEmpty();
        assertThat(defaults.budget()).isEqualTo(RagPipeline.Budget.defaults());
        RagPipeline.Request defaultQueries = new RagPipeline.Request(SESSION, "系统", LIMITS,
                RagPipeline.Budget.defaults());
        assertThat(defaultQueries.retrievalQueries()).isEmpty();
        RagPipeline.Request normalized = new RagPipeline.Request(SESSION, "系统", LIMITS,
                (List<String>) null, RagPipeline.Budget.defaults());
        assertThat(normalized.retrievalQueries()).isEmpty();
        assertThatThrownBy(() -> new RagPipeline.Outcome(List.of(), List.of(), List.of(),
                List.of(), null, true)).isInstanceOf(IllegalArgumentException.class);
    }

    private static void assertScope(QaPorts.OriginSnapshot origin,
            EvidenceSearchPort.Scope expected) {
        List<EvidenceSearchPort.Query> searched = new ArrayList<>();
        EvidenceSearchPort search = query -> {
            searched.add(query);
            return List.of();
        };
        RagPipeline pipeline = pipelineFor(search);
        RagPipeline.Request request = new RagPipeline.Request(SESSION, "系统", LIMITS);
        QaPorts.FrozenPath path = path(origin, List.of(userMessage("问题")));
        pipeline.prepare(path, request, query -> new float[] {1f},
                (question, candidates) -> List.of());
        EvidenceSearchPort.Revalidation revalidation = RagPipeline.retrieveForRerank(search, path,
                request, new float[] {1f});
        assertThat(searched).hasSize(2);
        assertThat(searched).extracting(EvidenceSearchPort.Query::scope)
                .containsOnly(expected);
        assertThat(revalidation.scope()).isEqualTo(expected);
        assertThat(revalidation.evidence()).isEmpty();
    }

    private static RagPipeline pipelineFor(EvidenceSearchPort search) {
        return new RagPipeline(search, new FakeMedia(), new CountingCounter());
    }

    private static EvidenceSearchPort searchForEvidenceWithMedia() {
        return query -> List.of(evidence("e1", "证据", "p=1",
                List.of(mediaRef(IMAGE_ONE, "p=1"))));
    }

    private static void assertRagFailure(ThrowingCallable call, String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(RagException.class,
                failure -> assertThat(failure.code()).isEqualTo(code));
    }

    private static QaPorts.FrozenPath directPath(String question) {
        return path(direct(), List.of(userMessage(question)));
    }

    private static QaPorts.OriginSnapshot direct() {
        return new QaPorts.OriginSnapshot(QaPorts.OriginType.DIRECT, null, null, null, TITLES);
    }

    private static QaPorts.FrozenPath path(QaPorts.OriginSnapshot origin,
            List<QaPorts.FrozenMessage> messages) {
        return new QaPorts.FrozenPath(OWNER, origin, 3L, messages, Set.of(), List.of());
    }

    private static QaPorts.FrozenMessage userMessage(String text) {
        return new QaPorts.FrozenMessage("USER", UUID.randomUUID(), text, List.of());
    }

    private static QaPorts.FrozenMessage currentUserWithAttachment(String text) {
        return new QaPorts.FrozenMessage("USER", UUID.randomUUID(), text, List.of(
                new QaPorts.AttachmentRef(ATTACHMENT, "notes.txt", "text/plain", 10L,
                        NOW.plusSeconds(3600), true)));
    }

    private static EvidenceSearchPort.Evidence evidence(String id, String text, String unitRef) {
        return evidence(id, text, unitRef, VERSION, FILE, List.of());
    }

    private static EvidenceSearchPort.Evidence evidence(String id, String text, String unitRef,
            List<EvidenceSearchPort.MediaRef> mediaRefs) {
        return evidence(id, text, unitRef, VERSION, FILE, mediaRefs);
    }

    private static EvidenceSearchPort.Evidence evidence(String id, String text, String unitRef,
            UUID versionId, UUID fileId, List<EvidenceSearchPort.MediaRef> mediaRefs) {
        return new EvidenceSearchPort.Evidence(id, MATERIAL, versionId, fileId, "chunk-" + id,
                "scope-m", "gen-1", 2L, 3L, new EvidenceSearchPort.Locator(unitRef, 0,
                        text.length()), text, mediaRefs, 1, "标题-" + id);
    }

    private static EvidenceSearchPort.MediaRef mediaRef(UUID mediaId, String unitRef) {
        return new EvidenceSearchPort.MediaRef(MATERIAL, VERSION, FILE, mediaId, "image/png",
                new EvidenceSearchPort.Locator(unitRef, 0, 1));
    }

    private static QaMediaPort.InlineMedia image(UUID imageId, String locator, int size) {
        return new QaMediaPort.InlineMedia(imageId, null, null, VERSION, FILE, "image/png",
                locator, new byte[size]);
    }

    private static final class CountingCounter implements TokenCounter {
        private TokenCounter.Count imageCount = new TokenCounter.Count(50, QaPorts.CountKind.EXACT);
        private TokenCounter.Count textCount;
        private boolean imageFailure;

        @Override
        public Count countText(String text) {
            if (textCount != null) {
                return textCount;
            }
            return new Count(text.codePoints().count(), QaPorts.CountKind.EXACT);
        }

        @Override
        public Count countImage(String mediaType, byte[] contentBytes, String locator) {
            if (imageFailure) {
                throw new IllegalStateException("image counter unavailable");
            }
            return imageCount;
        }
    }

    private static final class FakeMedia implements QaMediaPort {
        private PreparedMedia evidence = PreparedMedia.empty();
        private PreparedMedia attachments = PreparedMedia.empty();
        private RuntimeException evidenceFailure;
        private RuntimeException attachmentFailure;
        private boolean returnNullEvidence;
        private int evidenceCalls;
        private int attachmentCalls;

        @Override
        public PreparedMedia readForEvidence(UUID actorId, List<EvidenceLocator> locators,
                MediaBudget budget) {
            evidenceCalls++;
            if (evidenceFailure != null) {
                throw evidenceFailure;
            }
            return returnNullEvidence ? null : evidence;
        }

        @Override
        public PreparedMedia readForGeneration(UUID actorId, UUID sessionId,
                List<QaPorts.AttachmentRef> attachments, MediaBudget budget) {
            attachmentCalls++;
            if (attachmentFailure != null) {
                throw attachmentFailure;
            }
            return this.attachments;
        }
    }
}
