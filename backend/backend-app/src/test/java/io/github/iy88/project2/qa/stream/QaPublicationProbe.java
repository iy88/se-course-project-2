package io.github.iy88.project2.qa.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionRef;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.course.CourseAccountNames;
import io.github.iy88.project2.course.CourseIndexOutbox;
import io.github.iy88.project2.course.CoursePortsAdapter;
import io.github.iy88.project2.course.PracticeService;
import io.github.iy88.project2.course.PracticeViews;
import io.github.iy88.project2.qa.QaArchivedFailure;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaSessionService;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.access.QaDependencyAccess;
import io.github.iy88.project2.qa.access.QaSourceAccess;
import io.github.iy88.project2.qa.attachment.QaAttachmentLifecycle;
import io.github.iy88.project2.qa.attachment.QaAttachmentObjectRepository;
import io.github.iy88.project2.qa.attachment.QaAttachmentRepository;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Exercises QA admission against live publication rows and the persisted model-input basis. */
public final class QaPublicationProbe implements AutoCloseable {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = {QaSessionService.class, CoursePortsAdapter.class})
    static class Configuration { }

    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    private final QaPorts.GenerationIntake intake = mock(QaPorts.GenerationIntake.class);
    private final MaterialSourcePorts files = mock(MaterialSourcePorts.class);
    private final QaPorts.GenerationOptionsReader options = mock(QaPorts.GenerationOptionsReader.class);
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final QaPorts.DependencyAccess access;
    private final UUID actor = UUID.randomUUID();
    private final UUID course = UUID.randomUUID();
    private final UUID content = UUID.randomUUID();
    private final UUID section = UUID.randomUUID();

    QaPublicationProbe(PGSimpleDataSource source) throws ClassNotFoundException {
        jdbc = new JdbcTemplate(source);
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("qa-admission",
                Map.of("spring.flyway.enabled", "false", "spring.jpa.hibernate.ddl-auto", "none",
                        "spring.jpa.open-in-view", "false")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.registerBean(Clock.class, Clock::systemUTC);
        context.registerBean(MaterialSourcePorts.class, () -> files);
        when(intake.admissionInTx(any(), any())).thenReturn(
                new QaPorts.GenerationAdmission(java.util.Optional.empty(), false));
        context.registerBean(QaPorts.GenerationIntake.class, () -> intake);
        context.registerBean(QaPorts.GenerationOptionsReader.class, () -> options);
        context.registerBean(QaGenerationOptions.Policy.class, QaGenerationOptions.Policy::dashScopeVerified);
        context.registerBean(QaPorts.UsageProjection.class, () -> id -> QaViews.QueryTokenUsage.unknown());
        var meter = mock(QaPorts.ContextMeter.class);
        when(meter.measure(any(), any(), any(), any())).thenReturn(QaViews.ContextUsage.unavailable());
        context.registerBean(QaPorts.ContextMeter.class, () -> meter);
        stub(QaPorts.Attachments.class);
        stub(QaPorts.QaEventPort.class);
        stub(QaAttachmentRepository.class);
        stub(QaAttachmentObjectRepository.class);
        stub(QaAttachmentLifecycle.class);
        stub(CourseAccountNames.class);
        stub(CourseIndexOutbox.class);
        stub(MaterialPorts.class);
        stub(PublicationPort.class);
        context.registerBean(StreamPayloadCodec.class, () -> new StreamPayloadCodec());
        context.register(Configuration.class, CoursePortsAdapter.class, PracticeService.class,
                QaSourceAccess.class, QaSessionService.class,
                JpaContentReader.class, JpaAnswerBasisRepository.class, QaDependencyAccess.class,
                Class.forName("io.github.iy88.project2.course.CourseRepository"),
                Class.forName("io.github.iy88.project2.course.PracticeRepository"),
                Class.forName("io.github.iy88.project2.qa.QaRepository"),
                Class.forName("io.github.iy88.project2.qa.QaSnapshotAssembler"),
                Class.forName("io.github.iy88.project2.qa.QaGenerationService"));
        context.refresh();
        tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        access = context.getBean(QaPorts.DependencyAccess.class);
    }

    private void seed() {
        jdbc.update("INSERT INTO course(id, name, created_by) VALUES (?, 'A', ?)", course, actor);
        publish(content, 1);
    }

    private <T> void stub(Class<T> type) {
        context.registerBean(type, () -> mock(type));
    }

    private void publish(UUID next, long epoch) {
        tx.executeWithoutResult(status -> {
            jdbc.update("INSERT INTO course_content(id, course_id, kind, revision, name) VALUES (?, ?, 'PUBLISHED', ?, 'A')",
                    next, course, epoch);
            jdbc.update("""
                    INSERT INTO course_publication(content_id, course_id, publication_epoch, status, input_digest, index_scope)
                    VALUES (?, ?, ?, 'VERIFIED', 'digest', 'scope')
                    """, next, course, epoch);
            jdbc.update("UPDATE course SET current_published_content_id = ?, publication_epoch = ? WHERE id = ?",
                    next, epoch, course);
        });
    }

    void checkAdmissionOrder() {
        seed();
        var current = new QaPorts.DependencySet(actor, UUID.randomUUID(), List.of(), Set.of())
                .withCurrentSections(List.of(ref()));
        var stamp = access.probe(current);
        var release = new CompletableFuture<Void>();
        var modelResponse = new CompletableFuture<String>();
        var admitted = new CompletableFuture<Integer>();
        var generation = CompletableFuture.supplyAsync(() -> {
            tx.executeWithoutResult(status -> {
                assertThat(access.validateLockedDependenciesInTx(current, stamp).state())
                        .isEqualTo(QaPorts.DependencyState.VALID);
                admitted.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                release.orTimeout(10, TimeUnit.SECONDS).join();
            });
            return modelResponse.orTimeout(15, TimeUnit.SECONDS).join();
        }, Thread::startVirtualThread);
        int pid = admitted.orTimeout(10, TimeUnit.SECONDS).join();
        var replacement = CompletableFuture.runAsync(() -> publish(UUID.randomUUID(), 2), Thread::startVirtualThread);
        try {
            org.awaitility.Awaitility.await().atMost(5, TimeUnit.SECONDS).until(() -> Boolean.TRUE.equals(
                    jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid)))",
                            Boolean.class, pid)));
        } finally {
            release.complete(null);
        }
        replacement.orTimeout(10, TimeUnit.SECONDS).join();
        assertThat(generation.isDone()).isFalse();
        modelResponse.complete("frozen response");
        assertThat(generation.join()).isEqualTo("frozen response");
        var after = tx.execute(status -> access.validateLockedDependenciesInTx(current, stamp));
        assertThat(after.state()).isEqualTo(QaPorts.DependencyState.INVALID);
    }

    private SectionRef ref() {
        return new SectionRef(course, content, section, "SECTION_BODY", 1L, "generation", "scope", "chunk");
    }

    void checkArchives() {
        seed();
        configureOptions();
        var old = recordAnswer(null, ref());
        UUID active = UUID.randomUUID();
        publish(active, 2);
        archive(old, "COURSE_CONTENT_UNAVAILABLE");
        var offline = recordAnswer(null, new SectionRef(course, active, section, "SECTION_BODY", 2L,
                "generation", "scope", "chunk2"));
        UUID material = UUID.randomUUID();
        var file = recordAnswer(material, null);
        jdbc.update("INSERT INTO course_binding(id,content_id,target_type,material_id,created_by) VALUES (?,?,'COURSE',?,?)",
                UUID.randomUUID(), active, material, actor);
        var coursePort = context.getBean(CoursePorts.class);
        when(files.openability(any())).thenAnswer(call -> {
            List<UUID> versions = call.getArgument(0);
            return Map.of(versions.getFirst(), new MaterialSourcePorts.Openable(
                    coursePort.publiclyBoundMaterials(Set.of(material)).contains(material), "MATERIAL_NOT_PUBLIC"));
        });
        var path = new QaPorts.DependencySet(actor, file.session(), List.of(QaPorts.MessageRef.assistant(file.answer())), Set.of());
        var stamp = access.probe(path);
        var before = tx.execute(status -> access.validateLockedDependenciesInTx(path, stamp));
        assertThat(before.state()).isEqualTo(QaPorts.DependencyState.VALID);
        jdbc.update("UPDATE course SET current_published_content_id = NULL WHERE id = ?", course);
        archive(offline, "COURSE_CONTENT_UNAVAILABLE");
        archive(file, "MATERIAL_NOT_PUBLIC");
        verify(intake, never()).createInTx(any());
    }

    private void configureOptions() {
        var policy = QaGenerationOptions.Policy.dashScopeVerified();
        var settings = QaGenerationOptions.resolve(QaGenerationOptions.Request.defaults(), policy);
        when(options.capabilities()).thenReturn(QaGenerationOptions.capabilities(policy));
        when(options.readByAnswers(any())).thenAnswer(call -> {
            java.util.Collection<UUID> ids = call.getArgument(0);
            return ids.stream().collect(java.util.stream.Collectors.toMap(id -> id, id -> QaGenerationOptions.view(settings)));
        });
    }

    public record PracticeCourse(UUID course, UUID content, UUID section,
            QaPorts.OriginSnapshot coursePaper, QaPorts.OriginSnapshot courseItem,
            QaPorts.OriginSnapshot sectionPaper, QaPorts.OriginSnapshot sectionItem) { }

    /** Resolve real publications before the search transaction, rolling back all fixture rows. */
    public static PracticeCourse practiceCourse(PGSimpleDataSource source) throws ClassNotFoundException {
        try (var probe = new QaPublicationProbe(source)) {
            return probe.tx.execute(status -> {
                status.setRollbackOnly();
                probe.seed();
                probe.seedSection(probe.content);
                UUID coursePaper = probe.paper(probe.content, null, 0);
                UUID sectionPaper = probe.paper(probe.content, probe.section, 1);
                var origins = probe.context.getBean(QaPorts.SourceAccess.class);
                return new PracticeCourse(probe.course, probe.content, probe.section,
                        origins.verifyPractice(probe.course, null, coursePaper, null),
                        origins.verifyPractice(probe.course, null, coursePaper, 1),
                        origins.verifyPractice(probe.course, probe.section, sectionPaper, null),
                        origins.verifyPractice(probe.course, probe.section, sectionPaper, 1));
            });
        }
    }

    private void seedSection(UUID published) {
        UUID chapter = UUID.randomUUID();
        jdbc.update("UPDATE course_content SET intro = 'ScopeMetadata' WHERE id = ?", published);
        jdbc.update("INSERT INTO course_chapter(id, chapter_id, content_id, seq, title) VALUES (?, ?, ?, 1, 'Chapter')",
                UUID.randomUUID(), chapter, published);
        jdbc.update("""
                INSERT INTO course_section(id, section_id, content_id, chapter_id, seq, title, body_markdown)
                VALUES (?, ?, ?, ?, 1, 'PracticeSection', 'FirstBodyOnly')
                """, UUID.randomUUID(), section, published, chapter);
    }

    private UUID paper(UUID published, UUID target, int answer) {
        UUID version = UUID.randomUUID();
        String prefix = target == null ? "Course" : "Section";
        var items = List.of(new PracticeViews.Item("SINGLE", prefix + "FirstStem",
                        List.of(prefix + "FirstA", prefix + "FirstB"), 1 - answer),
                new PracticeViews.Item("SINGLE", prefix + "SecondStem",
                        List.of(prefix + "SecondA", prefix + "SecondB"), answer));
        jdbc.update("INSERT INTO course_practice(id, content_id, section_id, questions) VALUES (?, ?, ?, CAST(? AS jsonb))",
                version, published, target, JsonMapper.builder().build().writeValueAsString(items));
        return version;
    }

    void checkPracticeReplacement() {
        seed();
        configureOptions();
        seedSection(content);
        UUID oldVersion = paper(content, section, 0);
        var service = context.getBean(QaSessionService.class);
        var old = service.createSession(actor,
                new QaSessionService.CreateSessionCommand("PRACTICE", course, section, null, oldVersion, 1));
        var path = new QaPorts.DependencySet(actor, old.sessionId(), List.of(), Set.of());
        var stamp = access.probe(path);
        var before = tx.execute(status -> access.validateLockedDependenciesInTx(path, stamp));
        assertThat(before.state()).isEqualTo(QaPorts.DependencyState.VALID);
        var origins = context.getBean(QaPorts.SourceAccess.class);
        var original = origins.verifyPractice(course, section, oldVersion, null);
        var selected = origins.verifyPractice(course, section, oldVersion, 1);

        // Change only the answer key. The displayed paper cannot distinguish the two publications.
        UUID replacement = UUID.randomUUID();
        publish(replacement, 2);
        seedSection(replacement);
        UUID newVersion = paper(replacement, section, 1);
        var current = origins.verifyPractice(course, section, newVersion, null);
        assertThat(current.practice().text()).isEqualTo(original.practice().text());
        assertThat(origins.verifyPractice(course, section, newVersion, 1).practice().text())
                .isEqualTo(selected.practice().text());
        var ask = new QaSessionService.GenerationCommand(UUID.randomUUID(), "ASK", "Explain X", null,
                new QaSessionService.GenerationBase(null, old.historyRevision()), null);
        assertThatThrownBy(() -> service.acceptGeneration(actor, AccessLevel.STUDENT, old.sessionId(), ask))
                .isInstanceOf(QaArchivedFailure.class);
        var archived = service.getSession(actor, old.sessionId(), null);
        assertThat(archived.archiveReason()).isEqualTo("COURSE_CONTENT_UNAVAILABLE");
        assertThat(archived.origin().practiceVersionId()).isEqualTo(oldVersion);
        assertThat(archived.messages()).isEmpty();
        verify(intake, never()).createInTx(any());
    }

    private record Turn(UUID session, UUID answer) { }

    private Turn recordAnswer(UUID material, SectionRef evidence) {
        UUID session = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        StreamPersistenceIT.seedCompleted(session, answer, actor, course, material, evidence);
        return new Turn(session, answer);
    }

    private void archive(Turn turn, String expected) {
        var service = context.getBean(QaSessionService.class);
        var command = new QaSessionService.GenerationCommand(UUID.randomUUID(), "ASK", "follow up", null,
                new QaSessionService.GenerationBase(turn.answer(), "0"), null);
        assertThatThrownBy(() -> service.acceptGeneration(actor, AccessLevel.STUDENT, turn.session(), command))
                .isInstanceOf(QaArchivedFailure.class);
        var snapshot = service.getSession(actor, turn.session(), null);
        assertThat(snapshot.archiveReason()).isEqualTo(expected);
        assertThat(((QaViews.AssistantMessageView) snapshot.messages().getLast()).content()).isEqualTo("original answer");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM qa_answer_version WHERE session_id = ?",
                Integer.class, turn.session())).isOne();
    }

    @Override
    public void close() {
        context.close();
    }
}
