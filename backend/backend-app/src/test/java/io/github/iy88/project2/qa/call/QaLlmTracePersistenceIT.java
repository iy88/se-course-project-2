package io.github.iy88.project2.qa.call;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelDispatchTiming;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.model.QaModelCalls;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.bridge.QaGenerationBridgeSettings;
import io.github.iy88.project2.qa.bridge.QaModelCallGateway;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationWorkContext;
import io.github.iy88.project2.qa.rag.PlanSettings;
import io.github.iy88.project2.qa.rag.PromptAssembler;
import io.github.iy88.project2.qa.rag.RagMessage;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.rag.RetrievalOptions;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * PostgreSQL trace validation on a disposable database. Enabled only with -Dit.dbInitEnvFile;
 * never uses an existing development database or external services.
 */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class QaLlmTracePersistenceIT {
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final byte[] SYNTHETIC = "SYNTHETIC_RAW_BYTES_MARKER_9f3a"
            .getBytes(StandardCharsets.UTF_8);
    private static final QaGenerationOptions.Resolved DEFAULT_OPTIONS = QaGenerationOptions.resolve(
            QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.dashScopeVerified());

    private JdbcTemplate adminJdbc;
    private String database;
    private PGSimpleDataSource source;
    private JdbcTemplate jdbc;
    private AnnotationConfigApplicationContext context;
    private TransactionRunner transactions;
    private TransactionTemplate tx;
    private JpaQaLlmTrace trace;

    @BeforeEach
    void setUp() throws Exception {
        AdminSettings admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        database = "sk_l_trace_" + UUID.randomUUID().toString().replace("-", "");
        adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        adminJdbc.execute("CREATE DATABASE " + database);
        source = admin.source(database);
        jdbc = new JdbcTemplate(source);
        assertThat(Flyway.configure().dataSource(source).defaultSchema("public").load().migrate()
                .migrationsExecuted).isPositive();
        context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("trace-it",
                java.util.Map.of(
                        "spring.flyway.enabled", "false",
                        "spring.jpa.hibernate.ddl-auto", "none",
                        "spring.jpa.open-in-view", "false")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.register(JpaConfiguration.class);
        context.refresh();
        EntityManagerFactory factory = context.getBean(EntityManagerFactory.class);
        EntityManager shared = SharedEntityManagerCreator.createSharedEntityManager(factory);
        PlatformTransactionManager manager = context.getBean(PlatformTransactionManager.class);
        transactions = new SpringTransactionRunner(manager);
        tx = new TransactionTemplate(manager);
        trace = new JpaQaLlmTrace(shared, new JpaLlmCallMetadataSource(shared), CLOCK);
    }

    @AfterEach
    void tearDown() {
        if (context != null) {
            context.close();
        }
        if (adminJdbc != null && database != null) {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    @Test
    void concurrentFirstUseOfOnePromptKeepsBothCallsAndValidatesTheWinningMessage() throws Exception {
        UUID first = seedTraceCall(seed());
        UUID second = seedTraceCall(seed());
        UUID messageId = UUID.randomUUID();
        var prompt = new QaPorts.LlmMessage(messageId, "SYSTEM", "SYSTEM_TEMPLATE", null,
                "shared prompt", null, List.of());
        overlapMessageInserts(() -> trace.recordInputsInTx(first, List.of(prompt)),
                () -> trace.recordInputsInTx(second, List.of(prompt)));
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT call_id) FROM public.qa_llm_call_input"
                + " WHERE message_id = ?", Integer.class, messageId)).isEqualTo(2);
        var different = new QaPorts.LlmMessage(messageId, "SYSTEM", "SYSTEM_TEMPLATE", null,
                "different prompt", null, List.of());
        assertThatThrownBy(() -> tx.executeWithoutResult(transaction ->
                trace.recordInputsInTx(second, List.of(different))))
                .isInstanceOf(IllegalStateException.class).hasMessage("MESSAGE_IMMUTABLE_CONFLICT");
    }

    @Test
    void concurrentTitleOutputReplaysVerifyTheWinningMessage() throws Exception {
        UUID messageId = UUID.randomUUID();
        Runnable save = () -> trace.recordAuxiliaryOutputMessageInTx("TITLE", messageId, "title", null,
                QaPorts.OutputStatus.COMPLETE, NOW);
        overlapMessageInserts(save, save);
        assertThat(jdbc.queryForObject("SELECT content FROM public.qa_llm_message WHERE message_id = ?",
                String.class, messageId)).isEqualTo("title");
        assertThatThrownBy(() -> tx.executeWithoutResult(transaction ->
                trace.recordAuxiliaryOutputMessageInTx("TITLE", messageId, "other", null,
                        QaPorts.OutputStatus.COMPLETE, NOW)))
                .isInstanceOf(IllegalStateException.class).hasMessage("MESSAGE_IMMUTABLE_CONFLICT");
    }

    private void overlapMessageInserts(Runnable firstWrite, Runnable secondWrite) throws Exception {
        var inserted = new CountDownLatch(1);
        var commit = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var owner = executor.submit(() -> tx.executeWithoutResult(transaction -> {
                firstWrite.run();
                inserted.countDown();
                try {
                    assertThat(commit.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
            }));
            assertThat(inserted.await(5, TimeUnit.SECONDS)).isTrue();
            var contender = executor.submit(() -> tx.executeWithoutResult(transaction ->
                    secondWrite.run()));
            try {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (jdbc.queryForObject("""
                        SELECT count(*) FROM pg_stat_activity
                        WHERE datname = current_database() AND wait_event_type = 'Lock'
                            AND query LIKE '%INSERT INTO public.qa_llm_message%'
                        """, Integer.class) == 0) {
                    assertThat(System.nanoTime()).isLessThan(deadline);
                    Thread.sleep(10);
                }
            } finally {
                commit.countDown();
            }
            owner.get(5, TimeUnit.SECONDS);
            contender.get(5, TimeUnit.SECONDS);
        }
    }

    private UUID seedTraceCall(Seeded data) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.model_attempt
                    (call_id, provider, model, operation, purpose, started_at, outcome,
                     answer_version_id, execution_epoch, outbound_state, pricing_version, request_key)
                VALUES (?, 'test', 'fixture', 'GENERATION', 'QA_GENERATION', ?, 'PREPARED',
                        ?, 1, 'AUTHORIZED', 'test', ?)
                """, id, Timestamp.from(NOW), data.currentAnswerId(), id.toString());
        tx.executeWithoutResult(transaction -> trace.recordCallInTx(new QaPorts.LlmCall(
                id, data.currentAnswerId(), null, null, "QA_GENERATION", "GENERATE", "test", "fixture", "test",
                QaPorts.CallStatus.OUTBOUND_AUTHORIZED, null, QaPorts.OutputStatus.NONE, NOW, null, null, null)));
        return id;
    }

    @Test
    void titleCallHasItsOwnOutputAndNeverOverwritesTheAnswer() {
        var seeded = seed();
        var calls = new JdbcCalls(jdbc);
        var provider = new TestProvider();
        provider.generationReply = new GenerationProvider.GenerationResult("title", "stop",
                GenerationProvider.Usage.EMPTY, "低通滤波原理");
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace, transactions, CLOCK);
        var request = new io.github.iy88.project2.qa.QaSessionTitles.Request(
                seeded.sessionId(), seeded.generationId(), seeded.currentAnswerId());
        var input = new io.github.iy88.project2.qa.QaSessionTitles.Input(request,
                UUID.randomUUID(), seeded.currentQuestionId(), "低通滤波器有什么作用？", "保留低频信号，抑制高频噪声。");
        String title = gateway.title(input, () -> { });
        assertThat(title).isEqualTo("低通滤波原理");
        assertThat(trace.readCall(calls.lastCallId).orElseThrow().purpose()).isEqualTo("QA_TITLE");
        var output = trace.readOutputMessage(calls.lastCallId).orElseThrow();
        assertThat(output.content()).isEqualTo(title);
        assertThat(output.source()).isEqualTo("TITLE_OUTPUT");
        assertThat(output.messageId()).isNotEqualTo(seeded.currentAnswerId());
    }

    private void promotePartialOutputTwice(UUID callId, UUID answerId) {
        assertThat(trace.readCall(callId).orElseThrow().outputStatus())
                .isEqualTo(QaPorts.OutputStatus.PARTIAL);
        transactions.inTransaction(() -> {
            trace.promoteGenerationOutputInTx(answerId);
            trace.promoteGenerationOutputInTx(answerId);
            return null;
        });
    }

    @Test
    void orderedReadbackSingleContentCrossVersionAndCleanupReferences() {
        Seeded seeded = seed();
        UUID attachmentId = UUID.randomUUID();
        UUID originalObject = seedAttachment(seeded.sessionId(), attachmentId, "file.pdf", true);
        UUID derivedObject = seedAttachment(seeded.sessionId(), UUID.randomUUID(), "derived.png", false);
        UUID materialId = UUID.randomUUID();
        UUID materialVersionId = UUID.randomUUID();
        UUID materialFileId = UUID.randomUUID();
        UUID materialObjectId = UUID.randomUUID();
        seedMaterial(materialId, materialVersionId, materialFileId, materialObjectId);
        UUID derivedImageId = UUID.randomUUID();
        seedExtraction(attachmentId, derivedImageId, derivedObject);
        seedMessage(seeded.historyAnswerId(), "历史回答\r\n", "历史思考", seeded.historyAnswerId());

        var calls = new JdbcCalls(jdbc);
        var provider = new TestProvider();
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace, transactions, CLOCK);
        UUID qHistory = seeded.historyQuestionId();
        UUID aHistory = seeded.historyAnswerId();
        UUID qCurrent = seeded.currentQuestionId();
        var generation = new GenerationWorkContext(seeded.generationId(), seeded.sessionId(),
                UUID.randomUUID(), AccessLevel.STUDENT, qCurrent, seeded.currentAnswerId(),
                UUID.randomUUID(), List.of(QaPorts.MessageRef.user(qHistory),
                        QaPorts.MessageRef.assistant(aHistory), QaPorts.MessageRef.user(qCurrent)),
                GenerationStage.ACCEPTED, 0, 1, 1, UUID.randomUUID(), 1L, 0L, NOW,
                NOW.plusSeconds(120), NOW.plusSeconds(60), DEFAULT_OPTIONS);
        var attachmentImage = new RagMessage.ImagePart(derivedImageId, derivedObject, attachmentId,
                null, null, null, "image/png", "PAGE/p=1", SYNTHETIC);
        var materialImage = new RagMessage.ImagePart(UUID.randomUUID(), materialObjectId, null,
                materialId, materialVersionId, materialFileId, "image/jpeg", "PAGE/p=2", SYNTHETIC);
        String contextText = "<context>证据😀</context>";
        var messages = List.of(
                RagMessage.system("system template"),
                RagMessage.user("历史问题\r\n", List.of()),
                RagMessage.assistant("历史回答\r\n"),
                RagMessage.context(contextText, List.of(attachmentImage, materialImage)),
                RagMessage.user("当前问题", List.of()));
        UUID answerId = seeded.currentAnswerId();
        RWriter writer = new RWriter(jdbc, answerId);
        provider.deltas = List.of(GenerationProvider.GenerationDelta.thinking("思考\r\n"),
                GenerationProvider.GenerationDelta.content("最终正文"),
                GenerationProvider.GenerationDelta.content("\r\n[cite:1]"));
        provider.generationReply = new GenerationProvider.GenerationResult("gen-1", "stop",
                GenerationProvider.Usage.EMPTY, "最终正文\r\n[cite:1]", "思考\r\n");
        generationGatewayCall(gateway, generation, messages, writer);
        promotePartialOutputTwice(calls.lastCallId, answerId);

        var stored = trace.readCall(calls.lastCallId).orElseThrow();
        assertThat(stored.callId()).isEqualTo(calls.lastCallId);
        assertThat(stored.callId()).isNotEqualTo(generation.generationId());
        assertThat(stored.callId()).isNotEqualTo(generation.streamAttemptId());
        assertThat(stored.purpose()).isEqualTo("QA_GENERATION");
        assertThat(stored.status()).isEqualTo(QaPorts.CallStatus.SUCCEEDED);
        assertThat(stored.outputMessageId()).isEqualTo(answerId);
        assertThat(stored.outputStatus()).isEqualTo(QaPorts.OutputStatus.COMPLETE);
        assertThat(stored.sentAt()).isNotNull();
        assertThat(stored.endedAt()).isNotNull();
        assertThat(trace.readInputs(calls.lastCallId)).extracting(QaPorts.LlmCallInput::ordinal)
                .containsExactly(0, 1, 2, 3, 4);
        List<QaPorts.LlmMessage> recorded = trace.readMessages(calls.lastCallId);
        assertThat(recorded).extracting(QaPorts.LlmMessage::source)
                .containsExactly("SYSTEM_TEMPLATE", "QUESTION_VERSION", "ASSISTANT_OUTPUT",
                        "APPLICATION_CONTEXT", "QUESTION_VERSION");
        assertThat(recorded.get(1).messageId()).isEqualTo(qHistory);
        assertThat(recorded.get(2).messageId()).isEqualTo(aHistory);
        assertThat(recorded.get(4).messageId()).isEqualTo(qCurrent);
        assertThat(recorded.get(2).content()).isEqualTo("历史回答\r\n");
        assertThat(recorded.get(2).thinking()).isNull();
        assertThat(recorded.get(3).content()).isEqualTo(contextText);
        assertThat(recorded.get(3).objectReferences()).hasSize(2);
        var firstRef = recorded.get(3).objectReferences().getFirst();
        assertThat(firstRef.objectId()).isEqualTo(derivedObject);
        assertThat(firstRef.domain()).isEqualTo(QaPorts.ObjectDomain.TEMP_ATTACHMENT_IMAGE);
        assertThat(firstRef.messageOrdinal()).isEqualTo(3);
        int contextPosition = contextText.codePointCount(0, contextText.length());
        assertThat(contextPosition).isLessThan(contextText.length());
        assertThat(firstRef.contentPosition()).isEqualTo(contextPosition);
        var secondRef = recorded.get(3).objectReferences().get(1);
        assertThat(secondRef.objectId()).isEqualTo(materialObjectId);
        assertThat(secondRef.domain()).isEqualTo(QaPorts.ObjectDomain.MATERIAL_DERIVED_IMAGE);
        assertThat(secondRef.materialId()).isEqualTo(materialId);
        assertThat(secondRef.contentPosition()).isEqualTo(contextPosition);
        assertThat(trace.readReferences(answerId)).containsExactlyElementsOf(
                recorded.get(3).objectReferences());
        assertThat(trace.readOutputMessage(calls.lastCallId)).isPresent();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.qa_llm_message"
                + " WHERE answer_version_id = ?", Integer.class, answerId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.qa_llm_message"
                + " WHERE message_id = ?", Integer.class, aHistory)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT thinking FROM public.qa_llm_message"
                + " WHERE message_id = ?", String.class, aHistory)).isEqualTo("历史思考");

        verifyFollowUpCall(seeded, gateway, provider, calls, qCurrent, answerId);
        assertThat(countBinaryLike()).isZero();

        verifyCleanupKeepsPersistedContent(attachmentId, originalObject, derivedObject, answerId,
                recorded, calls);
    }

    private void verifyCleanupKeepsPersistedContent(UUID attachmentId, UUID originalObject,
            UUID derivedObject, UUID answerId, List<QaPorts.LlmMessage> recorded,
            JdbcCalls calls) {
        jdbc.update("DELETE FROM public.qa_attachment_extraction WHERE attachment_id = ?", attachmentId);
        jdbc.update("UPDATE public.qa_attachment_object SET object_state = 'DELETED'"
                + " WHERE id IN (?, ?)", originalObject, derivedObject);
        jdbc.update("UPDATE public.qa_attachment SET expires_at = stored_at + interval '1 second'"
                + " WHERE id = ?", attachmentId);
        assertThat(trace.readReferences(answerId)).containsExactlyElementsOf(
                recorded.get(3).objectReferences());
        assertThat(trace.readMessages(calls.lastCallId).get(2).content())
                .isEqualTo("最终正文\r\n[cite:1]");
    }

    @Test
    void persistsIdenticalAttachmentContextsAtDifferentTurnsAndKeepsPlaceholderSource() {
        Seeded seeded = seed();
        UUID previousQuestion = seeded.historyQuestionId();
        UUID previousAnswer = seeded.historyAnswerId();
        UUID question = seeded.currentQuestionId();
        seedMessage(previousAnswer, "上一轮回答", null, previousAnswer);
        var calls = new JdbcCalls(jdbc);
        var provider = new TestProvider();
        provider.deltas = List.of(GenerationProvider.GenerationDelta.content("追问正文"));
        provider.generationReply = new GenerationProvider.GenerationResult("gen-2", "stop",
                GenerationProvider.Usage.EMPTY, "追问正文", "");
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace, transactions, CLOCK);
        var refs = List.of(QaPorts.MessageRef.user(previousQuestion),
                QaPorts.MessageRef.assistant(previousAnswer), QaPorts.MessageRef.user(question));
        var generation = new GenerationWorkContext(seeded.generationId(), seeded.sessionId(),
                UUID.randomUUID(), AccessLevel.STUDENT, question, seeded.currentAnswerId(),
                UUID.randomUUID(), refs, GenerationStage.ACCEPTED, 0, 1, 1, UUID.randomUUID(), 1L, 0L,
                NOW, NOW.plusSeconds(120), NOW.plusSeconds(60), DEFAULT_OPTIONS);
        var block = RagMessage.context("<context>同名附件和相同内容</context>", List.of());
        var placeholder = new RagMessage("user", List.of(new RagMessage.TextPart(
                PromptAssembler.EMPTY_QUESTION_PLACEHOLDER)), RagMessage.Kind.ATTACHMENT_ONLY);
        var messages = List.of(RagMessage.system("system"), RagMessage.context("origin", List.of()),
                block, placeholder, RagMessage.assistant("上一轮回答"), block, RagMessage.user("追问", List.of()));
        generationGatewayCall(gateway, generation, messages, new RWriter(jdbc, seeded.currentAnswerId()));
        var recorded = trace.readMessages(calls.lastCallId);
        assertThat(recorded).extracting(QaPorts.LlmMessage::messageId).doesNotHaveDuplicates();
        assertThat(recorded).extracting(QaPorts.LlmMessage::source).containsExactly("SYSTEM_TEMPLATE",
                "APPLICATION_CONTEXT", "APPLICATION_CONTEXT", "EFFECTIVE_INPUT", "ASSISTANT_OUTPUT",
                "APPLICATION_CONTEXT", "QUESTION_VERSION");
        assertThat(recorded.get(3).sourceVersionId()).isEqualTo(previousQuestion);
        assertThat(recorded.get(4).messageId()).isEqualTo(previousAnswer);
        assertThat(recorded.getLast().messageId()).isEqualTo(question);
    }

    @Test
    void retryLinksPreviousActuallySentCallId() {
        Seeded seeded = seed();
        UUID retryQuestion = UUID.randomUUID();
        UUID retryAnswer = UUID.randomUUID();
        UUID retryGeneration = UUID.randomUUID();
        seedQuestionAnswerGeneration(seeded.sessionId(), retryQuestion, retryAnswer, retryGeneration);
        UUID previousCall = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.model_attempt
                    (call_id, provider, model, operation, purpose, started_at, outcome,
                     answer_version_id, execution_epoch, outbound_state, pricing_version,
                     sent_at, ended_at, error_code)
                VALUES (?, 'dashscope', 'general-model', 'GENERATION', 'QA_GENERATION', ?,
                        'FAILED', ?, 1, 'SENT', 'price-v1', ?, ?, 'MODEL_PROVIDER_FAILED')
                """, previousCall, Timestamp.from(NOW), retryAnswer, Timestamp.from(NOW),
                Timestamp.from(NOW));
        jdbc.update("INSERT INTO public.qa_llm_call (call_id, generation_id, stage, call_status)"
                + " VALUES (?, ?, 'GENERATE', 'FAILED')",
                previousCall, retryGeneration);
        var calls = new JdbcCalls(jdbc);
        var provider = new TestProvider();
        provider.deltas = List.of(GenerationProvider.GenerationDelta.content("retry ok"));
        provider.generationReply = new GenerationProvider.GenerationResult("gen-r", "stop",
                GenerationProvider.Usage.EMPTY, "retry ok", "");
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace, transactions, CLOCK);
        var context = new GenerationWorkContext(retryGeneration, seeded.sessionId(), UUID.randomUUID(),
                AccessLevel.STUDENT, retryQuestion, retryAnswer, UUID.randomUUID(),
                List.of(QaPorts.MessageRef.user(retryQuestion)), GenerationStage.ACCEPTED, 0, 1, 1,
                UUID.randomUUID(), 1L, 0L, NOW, NOW.plusSeconds(120), NOW.plusSeconds(60),
                DEFAULT_OPTIONS);
        var writer = new RWriter(jdbc, retryAnswer);
        gateway.generate(context, List.of(RagMessage.user("retry question", List.of())), 10L,
                NOW.plusSeconds(30), () -> { }, writer::append, reply -> {
                    writer.seal();
                    return 1L;
                }, UUID.randomUUID(), UUID.randomUUID());

        assertThat(calls.lastRequest.retryOfCallId()).isEqualTo(previousCall);
        assertThat(jdbc.queryForObject(
                "SELECT retry_of_call_id FROM public.model_attempt WHERE call_id = ?",
                UUID.class, calls.lastCallId)).isEqualTo(previousCall);
        assertThat(calls.lastCallId).isNotEqualTo(previousCall);
        var previous = trace.readCall(previousCall).orElseThrow();
        assertThat(previous.status()).isEqualTo(QaPorts.CallStatus.FAILED);
        assertThat(previous.sentAt()).isNotNull();
        var retried = trace.readCall(calls.lastCallId).orElseThrow();
        assertThat(retried.status()).isEqualTo(QaPorts.CallStatus.SUCCEEDED);
    }

    private void verifyFollowUpCall(Seeded seeded, QaModelCallGateway gateway,
            TestProvider provider, JdbcCalls calls, UUID qCurrent, UUID answerId) {
        UUID followQuestion = UUID.randomUUID();
        UUID followAnswer = UUID.randomUUID();
        UUID followGeneration = UUID.randomUUID();
        seedQuestionAnswerGeneration(seeded.sessionId(), followQuestion, followAnswer, followGeneration);
        var followContext = new GenerationWorkContext(followGeneration, seeded.sessionId(),
                UUID.randomUUID(), AccessLevel.STUDENT, followQuestion, followAnswer, UUID.randomUUID(),
                List.of(QaPorts.MessageRef.user(qCurrent), QaPorts.MessageRef.assistant(answerId),
                        QaPorts.MessageRef.user(followQuestion)),
                GenerationStage.ACCEPTED, 0, 1, 1, UUID.randomUUID(), 1L, 0L, NOW,
                NOW.plusSeconds(120), NOW.plusSeconds(60), DEFAULT_OPTIONS);
        calls.lastCallId = null;
        provider.deltas = List.of(GenerationProvider.GenerationDelta.content("追问正文"));
        provider.generationReply = new GenerationProvider.GenerationResult("gen-2", "stop",
                GenerationProvider.Usage.EMPTY, "追问正文", "");
        RWriter followWriter = new RWriter(jdbc, followAnswer);
        var followMessages = List.of(RagMessage.system("system template"),
                RagMessage.user("当前问题", List.of()), RagMessage.assistant("最终正文\r\n[cite:1]"),
                RagMessage.context("<context>next</context>", List.of()),
                RagMessage.user("追问", List.of()));
        generationGatewayCall(gateway, followContext, followMessages, followWriter);
        List<QaPorts.LlmMessage> follow = trace.readMessages(calls.lastCallId);
        assertThat(follow.get(1).messageId()).isEqualTo(qCurrent);
        assertThat(follow.get(2).messageId()).isEqualTo(answerId);
        assertThat(follow.get(2).content()).isEqualTo("最终正文\r\n[cite:1]");
        assertThat(follow.get(2).thinking()).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.qa_llm_message"
                + " WHERE answer_version_id = ?", Integer.class, followAnswer)).isEqualTo(1);
        assertThat(trace.readReferences(answerId)).hasSize(2);
        assertThat(trace.readReferences(followAnswer)).isEmpty();
    }

    private void generationGatewayCall(QaModelCallGateway gateway, GenerationWorkContext context,
            List<RagMessage> messages, RWriter writer) {
        gateway.generate(context, messages, 50L, NOW.plusSeconds(30), () -> { },
                writer::append, reply -> {
                    writer.seal();
                    return 1L;
                }, UUID.randomUUID(), UUID.randomUUID());
    }

    private int countBinaryLike() {
        String marker = "SYNTHETIC_RAW_BYTES_MARKER_9f3a";
        int count = 0;
        count += jdbc.queryForObject("SELECT count(*) FROM public.qa_llm_message"
                + " WHERE content ILIKE ? OR thinking ILIKE ?",
                Integer.class, "%" + marker + "%", "%" + marker + "%");
        count += jdbc.queryForObject("SELECT count(*) FROM public.qa_llm_message"
                + " WHERE content ILIKE '%data:%' OR content ILIKE '%base64%'"
                + " OR thinking ILIKE '%data:%' OR thinking ILIKE '%base64%'", Integer.class);
        count += jdbc.queryForObject("SELECT count(*) FROM public.qa_llm_call_input_object",
                Integer.class) > 0 ? 0 : 1;
        return count;
    }

    private Seeded seed() {
        UUID sessionId = UUID.randomUUID();
        jdbc.update("INSERT INTO public.qa_session (id, owner_id, origin_type, origin_snapshot)"
                + " VALUES (?, ?, 'DIRECT', jsonb_build_object('type','DIRECT','titleSnapshots','{}'::jsonb))", sessionId, UUID.randomUUID());
        UUID historyQuestion = UUID.randomUUID();
        UUID historyAnswer = UUID.randomUUID();
        seedQuestionAnswerGeneration(sessionId, historyQuestion, historyAnswer, UUID.randomUUID());
        UUID currentQuestion = UUID.randomUUID();
        UUID currentAnswer = UUID.randomUUID();
        UUID generation = UUID.randomUUID();
        seedQuestionAnswerGeneration(sessionId, currentQuestion, currentAnswer, generation);
        return new Seeded(sessionId, historyQuestion, historyAnswer, currentQuestion, currentAnswer,
                generation);
    }

    private void seedQuestionAnswerGeneration(UUID sessionId, UUID questionId, UUID answerId,
            UUID generationId) {
        jdbc.update("INSERT INTO public.qa_question_version (id, session_id, question_id, version_no,"
                + " prompt_markdown) VALUES (?, ?, ?, 1, 'question')", questionId, sessionId, questionId);
        jdbc.update("INSERT INTO public.qa_answer_version (id, session_id, question_version_id,"
                + " version_no, state) VALUES (?, ?, ?, 1, 'QUEUED')", answerId, sessionId, questionId);
        jdbc.update("""
                INSERT INTO public.qa_generation
                    (id, session_id, question_version_id, answer_version_id, actor_id, access_level,
                     request_id, payload_hash, state, stage, generation_deadline, accepted_at,
                     ended_at,
                     requested_query_rewrite_enabled, effective_query_rewrite_enabled,
                     effective_thinking_level, options_version, options_fingerprint)
                VALUES (?, ?, ?, ?, ?, 'STUDENT', ?, 'hash', 'COMPLETED', 'TERMINAL', ?, ?, ?,
                     false, false, 'MEDIUM', ?, ?)
                """, generationId, sessionId, questionId, answerId, UUID.randomUUID(),
                UUID.randomUUID(), Timestamp.from(NOW.plusSeconds(300)), Timestamp.from(NOW),
                Timestamp.from(NOW),
                DEFAULT_OPTIONS.version(), DEFAULT_OPTIONS.fingerprint());
    }

    private UUID seedAttachment(UUID sessionId, UUID attachmentId, String filename, boolean original) {
        UUID objectId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.qa_attachment_object
                    (id, immutable_key, media_type, size_bytes, checksum, object_state, created_at)
                VALUES (?, ?, 'image/png', 4, 'abcd', 'CONFIRMED', ?)
                """, objectId, "qa/attachment/l-it-" + objectId, Timestamp.from(NOW));
        if (original) {
            jdbc.update("""
                    INSERT INTO public.qa_attachment
                        (id, session_id, object_id, filename, media_type, size_bytes, stored_at,
                         expires_at)
                    VALUES (?, ?, ?, ?, 'image/png', 4, ?, ?)
                    """, attachmentId, sessionId, objectId, filename, Timestamp.from(NOW.minusSeconds(3600)),
                    Timestamp.from(NOW.plusSeconds(3600)));
        }
        return objectId;
    }

    private void seedMaterial(UUID materialId, UUID versionId, UUID fileId, UUID objectId) {
        jdbc.update("INSERT INTO public.material (id, name, current_maintainer_id, created_by)"
                + " VALUES (?, 'material', ?, ?)", materialId, UUID.randomUUID(), UUID.randomUUID());
        jdbc.update("INSERT INTO public.material_version (id, material_id, version_no,"
                + " version_status, created_by) VALUES (?, ?, 1, 'EDITING', ?)", versionId, materialId,
                UUID.randomUUID());
        jdbc.update("INSERT INTO public.material_object (id, object_key, object_status,"
                + " media_type, size_bytes, checksum) VALUES (?, ?, 'CONFIRMED', 'image/jpeg', 4, 'abcd')",
                objectId, "material/l-it-" + objectId);
        jdbc.update("INSERT INTO public.material_file (id, version_id, upload_id, object_id,"
                + " file_name, media_type, size_bytes, upload_status, extraction_status)"
                + " VALUES (?, ?, ?, NULL, 'file.pdf', 'application/pdf', 4, 'CONFIRMED', 'READY')",
                fileId, versionId, UUID.randomUUID());
    }

    private void seedExtraction(UUID attachmentId, UUID imageId, UUID derivedObject) {
        UUID extractionId = UUID.randomUUID();
        jdbc.update("INSERT INTO public.qa_attachment_extraction (id, attachment_id,"
                + " original_checksum, extractor_version, extraction_status, attempt, created_at)"
                + " VALUES (?, ?, 'abcd', 'l-it', 'READY', 1, ?)", extractionId, attachmentId,
                Timestamp.from(NOW));
        jdbc.update("INSERT INTO public.qa_attachment_image (id, extraction_id, ordinal, unit_type,"
                + " unit_ref, image_ordinal, kind, media_type, checksum, object_id)"
                + " VALUES (?, ?, 0, 'PAGE', 'p=1', 1, 'DERIVED', 'image/png', 'abcd', ?)",
                imageId, extractionId, derivedObject);
    }

    private void seedMessage(UUID messageId, String content, String thinking, UUID answerVersionId) {
        jdbc.update("""
                INSERT INTO public.qa_llm_message
                    (message_id, role, message_status, content, thinking, source,
                     answer_version_id, created_at, updated_at, sealed_at)
                VALUES (?, 'ASSISTANT', 'COMPLETED', ?, ?, 'ASSISTANT_OUTPUT', ?, ?, ?, ?)
                """, messageId, content, thinking, answerVersionId, Timestamp.from(NOW),
                Timestamp.from(NOW), Timestamp.from(NOW));
    }

    private static QaGenerationBridgeSettings settings() {
        RagPipeline.ModelLimits limits = new RagPipeline.ModelLimits(32000, 24000, 200);
        return new QaGenerationBridgeSettings("general-model", "rerank-model",
                limits, RagPipeline.Budget.defaults(), "price-v1", 100L,
                new RetrievalOptions(null, false, 0.0), PlanSettings.defaultsFor(limits), limits.inputLimitTokens());
    }

    private record Seeded(UUID sessionId, UUID historyQuestionId, UUID historyAnswerId,
            UUID currentQuestionId, UUID currentAnswerId, UUID generationId) { }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackages = {"io.github.iy88.project2.qa", "io.github.iy88.project2.postgresql"})
    static class JpaConfiguration {
    }

    private static final class RWriter {
        private final JdbcTemplate jdbc;
        private final UUID answerId;
        private boolean opened;

        RWriter(JdbcTemplate jdbc, UUID answerId) {
            this.jdbc = jdbc;
            this.answerId = answerId;
        }

        void append(GenerationProvider.GenerationDelta delta) {
            ensureOpen();
            String column = delta.isThinking() ? "thinking" : "content";
            jdbc.update("UPDATE public.qa_llm_message SET " + column + " = COALESCE(" + column
                    + ", '') || ?, message_status = 'STREAMING',"
                    + " updated_at = GREATEST(clock_timestamp(), updated_at + interval '1 millisecond')"
                    + " WHERE message_id = ?", delta.text(), answerId);
        }

        void seal() {
            ensureOpen();
            jdbc.update("UPDATE public.qa_llm_message SET message_status = 'COMPLETED', sealed_at = ?,"
                    + " updated_at = GREATEST(clock_timestamp(), updated_at + interval '1 millisecond')"
                    + " WHERE message_id = ?", Timestamp.from(NOW.plusSeconds(1)), answerId);
        }

        private void ensureOpen() {
            if (opened) {
                return;
            }
            opened = true;
            jdbc.update("""
                    INSERT INTO public.qa_llm_message
                        (message_id, role, message_status, content, thinking, source,
                         answer_version_id, created_at, updated_at, sealed_at)
                    VALUES (?, 'ASSISTANT', 'PREPARING', '', NULL, 'ASSISTANT_OUTPUT', ?,
                            ?, ?, NULL)
                    """, answerId, answerId, Timestamp.from(NOW), Timestamp.from(NOW));
        }
    }

    private static final class JdbcCalls implements QaModelCalls {
        private final JdbcTemplate jdbc;
        UUID lastCallId;
        QaCall lastRequest;
        ProviderReply lastReply;

        JdbcCalls(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public CallResult call(QaCall call, ProviderCallback callback) {
            lastRequest = call;
            UUID callId = UUID.randomUUID();
            lastCallId = callId;
            Instant now = Instant.now();
            jdbc.update("""
                    INSERT INTO public.model_attempt
                        (call_id, provider, model, operation, purpose, started_at, outcome,
                         answer_version_id, execution_epoch, outbound_state, pricing_version,
                         retry_of_call_id, request_key)
                    VALUES (?, ?, ?, ?, ?, ?, 'PREPARED', ?, ?, 'AUTHORIZED', ?, ?, ?)
                    """, callId, call.provider(), call.model(), call.operation().name(),
                    call.purpose().name(), Timestamp.from(now), call.answerVersionId(),
                    call.executionEpoch(), call.pricingVersion(), call.retryOfCallId(),
                    call.requestKey());
            jdbc.update("UPDATE public.model_attempt SET outbound_state = 'SENT', sent_at = ?"
                    + " WHERE call_id = ?", Timestamp.from(now), callId);
            ProviderReply reply;
            try {
                reply = callback.invoke(new ProviderInvocation(callId, call.taskId(), call.itemId(),
                        call.answerVersionId(), call.provider(), call.model(), call.operation(),
                        call.purpose(), now, call.deadline(), () -> { }, () -> { },
                        new ModelDispatchTiming(call.purpose(), now, now)));
            } catch (Exception failure) {
                reply = ProviderReply.unknown("MODEL_PROVIDER_RESULT_UNKNOWN");
            }
            lastReply = reply;
            String outcome = reply.success() ? "SUCCEEDED"
                    : reply.unknownOutcome() ? "UNKNOWN" : "FAILED";
            jdbc.update("UPDATE public.model_attempt SET outcome = ?, ended_at = ?,"
                    + " error_code = ?, provider_request_id = ? WHERE call_id = ?",
                    outcome, Timestamp.from(Instant.now()), reply.errorCode(),
                    reply.providerRequestId(), callId);
            if (reply.success()) {
                return new CallResult(callId, CallState.SUCCEEDED, ModelUsagePort.Outcome.SUCCEEDED,
                        true, true, BigDecimal.ZERO, reply.usage(), reply.providerRequestId(), null,
                        false, null, null);
            }
            CallState state = reply.unknownOutcome() ? CallState.UNKNOWN : CallState.FAILED;
            ModelUsagePort.Outcome usageOutcome = reply.unknownOutcome()
                    ? ModelUsagePort.Outcome.UNKNOWN : ModelUsagePort.Outcome.FAILED;
            return new CallResult(callId, state, usageOutcome, true, true, null, reply.usage(),
                    reply.providerRequestId(), reply.errorCode(), reply.retryable(), null, null);
        }

        @Override
        public CallResult callStreamingTask(QaCall call, ProviderCallback callback) {
            return call(call, callback);
        }

        @Override
        public int recoverExpired() {
            return 0;
        }
    }

    private static final class TestProvider implements GenerationProvider {
        List<GenerationDelta> deltas = List.of();
        GenerationResult generationReply;

        @Override
        public String provider() {
            return "dashscope";
        }

        @Override
        public ProviderCapabilities capabilities() {
            return new ProviderCapabilities(Set.of("general-model"), Set.of("general-model"));
        }

        @Override
        public GenerationResult stream(GenerationRequest request, Consumer<GenerationDelta> onDelta) {
            for (GenerationDelta delta : deltas) {
                onDelta.accept(delta);
            }
            return generationReply;
        }

        @Override
        public RerankResult rerank(RerankRequest request) {
            throw new UnsupportedOperationException();
        }
    }

    private record AdminSettings(String url, String username, String password) {
        static AdminSettings load(Path file) throws IOException {
            var properties = new Properties();
            try (var reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            }
            if (!"dev".equals(properties.getProperty("APP_ENV"))) {
                throw new IllegalArgumentException("The PostgreSQL integration file must set APP_ENV=dev");
            }
            return new AdminSettings(required(properties, "DATABASE_URL"),
                    required(properties, "DATABASE_USERNAME"),
                    required(properties, "DATABASE_PASSWORD"));
        }

        String database() {
            return url.substring(url.lastIndexOf('/') + 1);
        }

        PGSimpleDataSource source(String targetDatabase) {
            int slash = url.lastIndexOf('/');
            var source = new PGSimpleDataSource();
            source.setUrl(url.substring(0, slash + 1) + targetDatabase);
            source.setUser(username);
            source.setPassword(password);
            return source;
        }

        private static String required(Properties properties, String key) {
            String value = properties.getProperty(key);
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(key + " is required");
            }
            return value;
        }
    }
}
