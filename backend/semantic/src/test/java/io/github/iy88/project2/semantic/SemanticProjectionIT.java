package io.github.iy88.project2.semantic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.contracts.semantic.SemanticAccountPort;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort.CourseEntry;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort.NodeKey;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort.Section;
import io.github.iy88.project2.contracts.semantic.SemanticLearningPort;
import io.github.iy88.project2.contracts.semantic.SemanticLearningPort.SectionVisit;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.SourceChunk;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.SourceManifestRef;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.SourcePage;
import io.github.iy88.project2.semantic.SemanticViews.Scope;
import io.github.iy88.project2.semantic.async.PageResult;
import io.github.iy88.project2.semantic.async.SemanticDirty;
import io.github.iy88.project2.semantic.async.SemanticTaskType;
import io.lettuce.core.RedisClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
@EnabledIfSystemProperty(named = "it.envFile", matches = ".+")
class SemanticProjectionIT {
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableJpaRepositories(basePackageClasses = Corpora.class)
    @EntityScan(basePackageClasses = Corpus.class)
    static class Config { }

    private static final String GEN = "test-document";
    private static final Instant NOW = Instant.parse("2026-12-20T08:00:00Z");
    private final String database = "semantic_graph_" + UUID.randomUUID().toString().replace("-", "");
    private final UUID account = UUID.randomUUID();
    private final CourseEntry a = course("A");
    private final CourseEntry b = course("B");
    private final JsonMapper json = JsonMapper.builder().build();
    private final SemanticSourcePort source = mock(SemanticSourcePort.class);
    private final SemanticCourseCatalogPort catalog = mock(SemanticCourseCatalogPort.class);
    private final SemanticLearningPort learning = mock(SemanticLearningPort.class);
    private final SemanticDirty dirty = mock(SemanticDirty.class);
    private final SemanticAccountPort accounts = mock(SemanticAccountPort.class);
    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private Corpora corpora;
    private ProfileStore profiles;
    private SemanticComputation jobs;
    private ReadPolicy policy;
    private NetworkReader reader;
    private RedisClient client;
    private NeighborCache cache;
    private List<CourseEntry> visible = List.of(a, b);

    @BeforeEach
    void open() throws Exception {
        var props = settings("it.dbInitEnvFile");
        String url = props.getProperty("DATABASE_URL");
        assertThat(url).matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/[a-zA-Z0-9_]+");
        admin = new JdbcTemplate(dataSource(url, props));
        admin.execute("create database " + database);
        var data = dataSource(url.substring(0, url.lastIndexOf('/') + 1) + database, props);
        Flyway.configure().dataSource(data).load().migrate();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("semantic",
                java.util.Map.of("spring.jpa.hibernate.ddl-auto", "none", "spring.flyway.enabled", "false")));
        context.registerBean("dataSource", javax.sql.DataSource.class, () -> data);
        context.register(Config.class);
        context.refresh();
        jdbc = new JdbcTemplate(data);
        tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        corpora = context.getBean(Corpora.class);
        String redis = settings("it.envFile").getProperty("REDIS_URL");
        assertThat(redis).matches("redis://127[.]0[.]0[.]1:[0-9]+(?:/[0-9]+)?");
        client = RedisClient.create(redis);
        var settings = new SemanticSettings(new MockEnvironment().withProperty("SEMANTIC_QUERY_BATCH_SIZE", "1"));
        cache = new NeighborCache(client.connect(), settings, database, json);
        var index = new VectorIndex(jdbc);
        var query = new ExactNeighbors(jdbc, settings, cache);
        profiles = new ProfileStore(jdbc, json, cache);
        policy = new ReadPolicy(accounts, catalog, source, corpora, settings);
        jobs = new SemanticComputation(new VectorProjection(source, catalog, index, corpora, dirty, settings, json),
                new NetworkProjection(corpora, index, query, settings, source, jdbc, json),
                new PersonalProjection(learning, accounts, catalog, source, corpora, index, query, profiles,
                        settings, dirty, json),
                new LearnerRefresh(learning, accounts, source, profiles, dirty, settings, json));
        reader = new NetworkReader(policy, dirty, new NetworkRows(jdbc),
                new NetworkCursor(java.util.Base64.getUrlEncoder().encodeToString(new byte[32])));
        when(source.currentGeneration()).thenReturn(GEN);
        when(accounts.eligibleAccounts(any())).thenReturn(Set.of(account));
        when(catalog.readCurrent(eq(account), any())).thenAnswer(call -> find(call.getArgument(1)));
        when(catalog.readCurrent(any())).thenAnswer(call -> find(call.getArgument(0)));
    }

    private List<CourseEntry> find(Collection<UUID> ids) {
        return visible.stream().filter(c -> ids.contains(c.courseId())).toList();
    }

    private static Properties settings(String property) throws Exception {
        var props = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(System.getProperty(property)))) {
            props.load(reader);
        }
        return props;
    }

    private static PGSimpleDataSource dataSource(String url, Properties props) {
        var source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(props.getProperty("DATABASE_USERNAME"));
        source.setPassword(props.getProperty("DATABASE_PASSWORD"));
        return source;
    }

    @AfterEach
    void close() {
        if (client != null) {
            client.shutdown();
        }
        context.close();
        if (admin != null) {
            admin.execute("drop database if exists " + database + " with (force)");
        }
    }

    @Test
    void projectsFrozenPagesPublishesThreeFamiliesAndFiltersBothEndsAtReadTime() {
        project(a, List.of(1f, 0f), List.of(0.8f, 0.6f));
        project(b, List.of(1f, 0f), List.of(0f, 1f));
        project(a, List.of(1f, 0f), List.of(0.8f, 0.6f));
        assertThat(corpora.findById(GEN).orElseThrow().corpusRevision).isEqualTo(2);
        run(SemanticTaskType.NETWORK, GEN);
        var global = new Scope(null, null, false, null);
        var graph = reader.graph(account, global, null, null, 60);
        var category = new SemanticViews.Category(a.categoryId(), a.categoryName());
        assertThat(graph.nodes()).extracting(SemanticViews.Node::category).containsExactlyInAnyOrder(category, null);
        assertThat(graph.edges()).singleElement().satisfies(edge -> {
            assertThat(edge.edgeType()).isEqualTo("COURSE_SIMILARITY");
            assertThat(edge.similarity()).isBetween(.89, .90);
        });
        var section = new Scope(a.courseId(), a.sections().getFirst().sectionId(), true, null);
        var focused = reader.graph(account, section, graph.projectionId(), null, 60);
        assertThat(focused.nodes()).filteredOn(node -> a.courseId().equals(node.courseId()))
                .extracting(SemanticViews.Node::category).isNotEmpty().containsOnly(category);
        assertThat(focused.edges()).extracting(SemanticViews.Edge::edgeType)
                .contains("SECTION_LOCAL_SIMILARITY", "SECTION_CROSS_SIMILARITY", "COURSE_MEMBERSHIP");
        var first = reader.graph(account, global, null, null, 1);
        var second = reader.graph(account, global, null, first.nextCursor(), 1);
        assertThat(second.nodes()).doesNotContainAnyElementsOf(first.nodes());
        assertThat(second.nextCursor()).isNull();
        assertThatThrownBy(() -> reader.graph(account, section, null, first.nextCursor(), 1))
                .isInstanceOf(SemanticViews.Invalid.class);
        when(catalog.searchTitles(eq(account), eq("A"), any(), eq(""), anyInt()))
                .thenReturn(List.of(VectorNode.key(a.courseId(), null)));
        assertThat(reader.search(account, "A", null, null, 20).items())
                .extracting(SemanticViews.Node::category).containsExactly(category);
        run(SemanticTaskType.NETWORK, GEN);
        assertThat(cache.hits.sum()).isPositive();
        assertThat(reader.graph(account, section, null, null, 60).edges())
                .containsExactlyElementsOf(focused.edges());
        assertThatThrownBy(() -> reader.graph(account, global, graph.projectionId(), null, 60))
                .isInstanceOf(SemanticViews.Changed.class);
        visible = List.of(a);
        assertThat(reader.graph(account, global, null, null, 60).edges()).isEmpty();
        assertThat(reader.graph(account, section, null, null, 60).nodes())
                .allMatch(node -> node.courseId().equals(a.courseId()));
        verifyRecommendations();
    }

    @Test
    void distinguishesAnEmptyDatabaseFromInitialBuildAndFailure() {
        var scope = new Scope(null, null, false, null);
        when(dirty.networkState(GEN)).thenReturn(SemanticDirty.NetworkState.IDLE,
                SemanticDirty.NetworkState.UPDATING, SemanticDirty.NetworkState.FAILED);
        assertThat(reader.graph(account, scope, null, null, 60).networkAvailability())
                .isEqualTo(SemanticViews.Availability.EMPTY);
        assertThat(reader.graph(account, scope, null, null, 60).networkAvailability())
                .isEqualTo(SemanticViews.Availability.UPDATING);
        assertThatThrownBy(() -> reader.graph(account, scope, null, null, 60))
                .isInstanceOf(SemanticViews.Unavailable.class);
    }

    @Test
    void reconcilesWithdrawalsAndProtectsPublishedAndResumableSnapshotsUntilRetirement() {
        project(a, List.of(1f, 0f), List.of(0.8f, 0.6f));
        project(b, List.of(1f, 0f), List.of(0f, 1f));
        UUID first = run(SemanticTaskType.NETWORK, GEN);
        visible = List.of(a);
        UUID waiting = UUID.randomUUID();
        when(catalog.scanPendingFirstPublications(any(), anyInt())).thenAnswer(call -> {
            UUID after = call.getArgument(0);
            return after == null || after.toString().compareTo(waiting.toString()) < 0 ? List.of(waiting) : List.of();
        });
        when(catalog.scanCurrent(any(), anyInt())).thenAnswer(call -> {
            UUID after = call.getArgument(0);
            return after == null || after.toString().compareTo(a.courseId().toString()) < 0 ? List.of(a) : List.of();
        });
        run(SemanticTaskType.VECTOR, "*");
        verify(dirty).awaitFirstPublication(waiting);
        verify(dirty).markRecovery(GEN, 2L);
        verify(dirty).mark(SemanticTaskType.VECTOR, b.courseId().toString());
        verify(dirty).mark(SemanticTaskType.VECTOR, a.courseId().toString());
        when(source.freezePublishedVectorManifest(b.courseId(), GEN)).thenReturn(Optional.empty());
        run(SemanticTaskType.VECTOR, b.courseId().toString());
        assertThat(corpora.findById(GEN).orElseThrow().corpusRevision).isEqualTo(3);
        var retention = new SemanticRetention(jdbc, new SemanticSettings(new MockEnvironment()), source, cache);
        jdbc.update("update semantic_vector_projection set retired_at=now()-interval '8 days' where valid_until is not null");
        jdbc.update("update semantic_vector_value set created_at=now()-interval '8 days'");
        jdbc.update("update semantic_network_neighbor set created_at=now()-interval '8 days'");
        tx.executeWithoutResult(ignored -> retention.prune());
        assertThat(mapped(b)).isEqualTo(3);
        assertThat(edges(first)).isPositive();
        UUID pinned = pinPersonalRevision();
        UUID replacement = run(SemanticTaskType.NETWORK, GEN, 3L);
        tx.executeWithoutResult(ignored -> retention.prune());
        assertThat(edges(first)).isZero();
        assertThat(edges(replacement)).isPositive();
        assertThat(mapped(b)).isEqualTo(3);
        jdbc.update("update semantic_compute_state set active_batch_id=null");
        jdbc.update("update semantic_compute_batch set compute_batch_status='SUCCEEDED',checkpoint=null where batch_id=?", pinned);
        tx.executeWithoutResult(ignored -> retention.prune());
        assertThat(mapped(b)).isZero();
        assertThat(mapped(a)).isEqualTo(3);
        assertThat(jdbc.queryForObject("""
                select count(*) from semantic_vector_value v where not exists (
                    select 1 from semantic_vector_projection p where p.vector_digest=v.vector_digest)
                """, Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from semantic_compute_batch", Integer.class)).isOne();
        jdbc.update("update semantic_compute_batch set retired_at=now()-interval '8 days'");
        jdbc.update("insert into semantic_recommend_dispatch_receipt values (?,?,?,?,now()-interval '8 days')",
                GEN, 2, account, pinned);
        tx.executeWithoutResult(ignored -> retention.prune());
        assertThat(jdbc.queryForObject("select count(*) from semantic_compute_batch", Integer.class)).isZero();
        assertThat(edges(replacement)).isPositive();
        when(dirty.networkState(GEN)).thenReturn(SemanticDirty.NetworkState.FAILED);
        var scope = new Scope(null, null, false, null);
        assertThat(reader.graph(account, scope, null, null, 60).nodes()).hasSize(1);
        when(source.currentGeneration()).thenReturn("new-generation");
        tx.executeWithoutResult(ignored -> retention.prune());
        assertThat(edges(replacement)).isPositive();
        jdbc.update("""
                insert into semantic_corpus(model_generation, network_projection_id, network_revision, computed_at)
                values ('new-generation',?,0,now())
                """, UUID.randomUUID());
        tx.executeWithoutResult(ignored -> retention.prune());
        assertThat(mapped(a)).isEqualTo(3);
        jdbc.update("update semantic_corpus set inactive_since=now()-interval '8 days' where model_generation=?", GEN);
        tx.executeWithoutResult(ignored -> retention.prune());
        assertThat(mapped(a)).isZero();
    }

    private int mapped(CourseEntry course) {
        return jdbc.queryForObject("select count(*) from semantic_vector_projection where course_id=?", Integer.class,
                course.courseId());
    }

    private int edges(UUID graph) {
        return jdbc.queryForObject("select count(*) from semantic_network_neighbor where network_projection_id=?",
                Integer.class, graph);
    }

    private UUID pinPersonalRevision() {
        UUID batch = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        jdbc.update("""
                insert into semantic_compute_state(task_type,scope_key,recovery_epoch,dirty_revision)
                values ('PERSONAL',?,?,1)
                """, account.toString(), epoch);
        jdbc.update("""
                insert into semantic_compute_batch(batch_id,task_type,scope_key,recovery_epoch,compute_batch_status,
                    captured_from_revision,captured_to_revision,window_first_dirty_at,window_last_dirty_at,
                    window_hard_due_at,task_deadline_at,dispatch_no,execution_epoch,attempt_count,retry_at,checkpoint)
                values (?,'PERSONAL',?,?,'READY',1,1,now(),now(),now(),now()+interval '10 minutes',1,1,0,now(),
                    jsonb_build_object('gen',cast(? as text),'revision',2))
                """, batch, account.toString(), epoch, GEN);
        jdbc.update("update semantic_compute_state set active_batch_id=? where scope_key=?", batch, account.toString());
        return batch;
    }

    @Test
    void evictsOnlyTheDeletedLearnerAndReturnsTheAdmissionBudget() {
        var hits = List.of(new Neighbor("COURSE:" + a.courseId(), "digest", .8));
        cache.put("mine", hits, account);
        cache.put("other", hits, UUID.randomUUID());
        cache.put("shared", hits);
        assertThat(cache.read("mine", 1)).isEqualTo(hits);
        profiles.clear(account);
        assertThat(cache.read("mine", 1)).isNull();
        assertThat(cache.read("other", 1)).isEqualTo(hits);
        assertThat(cache.read("shared", 1)).isEqualTo(hits);
        cache.put("mine", hits, account);
        assertThat(cache.read("mine", 1)).isEqualTo(hits);
    }

    @Test
    void enforcesCacheCapacityAndKeepsFirstTtlOnDuplicateAdmission() {
        var settings = new SemanticSettings(new MockEnvironment().withProperty("SEMANTIC_QUERY_CACHE_MAX_KEYS", "1"));
        try (var connection = client.connect()) {
            var bounded = new NeighborCache(connection, settings, database, json);
            var hits = List.of(new Neighbor("COURSE:" + a.courseId(), "digest", .8));
            bounded.put("first", hits);
            String first = database + ":{semantic-v1}:first";
            long ttl = connection.sync().pttl(first);
            bounded.put("first", List.of());
            bounded.put("second", hits);
            assertThat(connection.sync().pttl(first)).isPositive().isLessThanOrEqualTo(ttl);
            assertThat(bounded.read("first", 1)).isEqualTo(hits);
            assertThat(bounded.read("second", 1)).isNull();
            assertThat(bounded.skipped.sum()).isEqualTo(2);
            connection.sync().set(first, "bad json");
            assertThat(bounded.read("first", 1)).isNull();
        }
    }

    private void verifyRecommendations() {
        visible = List.of(a, b);
        var first = visit(0, 0);
        var repeated = visit(0, 1);
        var next = visit(1, 2);
        when(learning.readRecentSectionVisits(eq(account), any(), anyInt()))
                .thenReturn(List.of(next, repeated, first));
        when(learning.readVisitedCourseIds(eq(account), any())).thenReturn(Set.of(a.courseId()));
        run(SemanticTaskType.PERSONAL, account.toString());
        assertThat(jdbc.queryForObject("select interest_embedding <-> '[0.96,0.12]'::vector from semantic_profile",
                Double.class)).isLessThan(1e-6);
        var key = new NodeKey(a.courseId(), next.sectionId(), a.contentId());
        when(catalog.validateNodes(eq(account), any())).thenReturn(List.of(
                new SemanticCourseCatalogPort.Node(key, a.sections().getLast().chapterId(), "A2")));
        var recommendations = new Recommendations(profiles, policy, learning,
                ids -> new LearningPorts.Counts(NOW, List.of(new LearningPorts.Count(b.courseId(), 3))), dirty);
        assertThat(recommendations.read(account, 4).items()).singleElement().satisfies(item -> {
            assertThat(item.courseId()).isEqualTo(b.courseId());
            assertThat(item.reason().title()).isEqualTo("A2");
            assertThat(item.accessSummary().studentCount()).isEqualTo(3);
        });
        when(learning.readVisitedCourseIds(eq(account), any())).thenReturn(Set.of(a.courseId(), b.courseId()));
        assertThat(recommendations.read(account, 4).items()).isEmpty();
        when(learning.openSectionLearnerScan()).thenReturn(new SemanticLearningPort.LearnerScanRef(null, NOW));
        when(learning.readSectionLearnerAccounts(any(), any(), anyInt()))
                .thenReturn(new SemanticLearningPort.LearnerAccountPage(List.of(), null, true));
        var batch = run(SemanticTaskType.CORPUS, GEN);
        verify(dirty).dispatchLearner(GEN, 2, account, batch);
        when(accounts.eligibleAccounts(any())).thenReturn(Set.of());
        assertThatThrownBy(() -> recommendations.read(account, 4)).isInstanceOf(SemanticViews.Forbidden.class);
        run(SemanticTaskType.PERSONAL, account.toString());
        assertThat(profiles.read(account)).isNull();
        assertThat(profiles.items(account)).isEmpty();
    }

    private SectionVisit visit(int section, int seconds) {
        return new SectionVisit(a.courseId(), a.contentId(), a.sections().get(section).sectionId(),
                UUID.randomUUID(), NOW.plusSeconds(seconds));
    }

    private UUID run(SemanticTaskType type, String key) {
        return run(type, key, 2L);
    }

    private UUID run(SemanticTaskType type, String key, long revision) {
        UUID batch = UUID.randomUUID();
        String checkpoint = null;
        for (int page = 0; page < 20; page++) {
            var work = jobs.prepare(type, key, GEN, revision, batch, checkpoint);
            var result = tx.execute(ignored -> work.commit());
            if (result.outcome() == PageResult.Outcome.COMPLETE) {
                return batch;
            }
            assertThat(result.outcome()).isEqualTo(PageResult.Outcome.NEXT);
            checkpoint = result.checkpoint();
        }
        throw new AssertionError("Task did not finish within the fixture's bound");
    }

    private void project(CourseEntry course, List<Float> one, List<Float> two) {
        var ref = new SourceManifestRef(course.courseId(), course.contentId(), 1, GEN, "id", "digest", 2, 2);
        when(source.freezePublishedVectorManifest(course.courseId(), GEN)).thenReturn(Optional.of(ref));
        when(source.readFrozenVectorPage(ref, null, 1)).thenReturn(new SourcePage(ref,
                List.of(chunk(course, 0, one)), "page2", false));
        when(source.readFrozenVectorPage(ref, "page2", 1)).thenReturn(new SourcePage(ref,
                List.of(chunk(course, 1, two)), null, true));
        run(SemanticTaskType.VECTOR, course.courseId().toString());
    }

    private static SourceChunk chunk(CourseEntry course, int position, List<Float> values) {
        var section = course.sections().get(position);
        return new SourceChunk("k" + position, "SECTION_BODY",
                new SemanticSourcePort.Locator(section.chapterId(), section.sectionId()), values.toString(), values);
    }

    private static CourseEntry course(String title) {
        UUID chapter = UUID.randomUUID();
        return new CourseEntry(UUID.randomUUID(), UUID.randomUUID(), 1, title, "intro", null, UUID.randomUUID(),
                "A".equals(title) ? "数据库系统" : null, List.of(), NOW,
                List.of(new Section(chapter, "chapter", UUID.randomUUID(), title + "1"),
                        new Section(chapter, "chapter", UUID.randomUUID(), title + "2")));
    }
}
