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
    private MatrixNeighbors matrix;
    private ReadPolicy policy;
    private NetworkReader reader;
    private RedisClient client;
    private PersonalRecommendationCache cache;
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
        var settings = new SemanticSettings(new MockEnvironment().withProperty("SEMANTIC_QUERY_BATCH_SIZE", "1"));
        context.registerBean(SemanticSettings.class, () -> settings);
        context.registerBean(NetworkBuildStore.class);
        context.register(Config.class);
        context.refresh();
        jdbc = new JdbcTemplate(data);
        tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        corpora = context.getBean(Corpora.class);
        String redis = settings("it.envFile").getProperty("REDIS_URL");
        assertThat(redis).matches("redis://127[.]0[.]0[.]1:[0-9]+(?:/[0-9]+)?");
        client = RedisClient.create(redis);
        cache = new PersonalRecommendationCache(client.connect(), settings, database, json);
        var index = new VectorIndex(jdbc);
        var query = new PersonalRecommendationQuery(jdbc, settings, cache);
        profiles = new ProfileStore(jdbc, json, cache);
        policy = new ReadPolicy(accounts, catalog, source, corpora, settings);
        matrix = new MatrixNeighbors(settings);
        jobs = new SemanticComputation(new VectorProjection(source, catalog, index, corpora, dirty, settings, json),
                new NetworkProjection(corpora, settings, source, json,
                        context.getBean(NetworkBuildStore.class), matrix),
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
        if (matrix != null) {
            matrix.close();
        }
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
        assertThat(cache.hits.sum() + cache.misses.sum()).isZero();
        assertThat(corpora.findById(GEN).orElseThrow().networkAlgorithm).isEqualTo(NetworkBuildStore.ALGORITHM);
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

    @Test
    void resumesEjmlPagesAcrossBudgetChangesWithoutPublishingPartialResults() {
        populate(12, 20, 64);
        var original = run(SemanticTaskType.NETWORK, GEN, 1);
        var small = limited(1);
        var batch = UUID.randomUUID();
        var work = small.prepare(GEN, 1, batch, null, 1);
        tx.executeWithoutResult(status -> {
            assertThat(work.commit().outcome()).isEqualTo(PageResult.Outcome.NEXT);
            status.setRollbackOnly();
        });
        assertThat(edges(batch)).isZero();
        var first = tx.execute(ignored -> work.commit());
        assertThat(first.outcome()).isEqualTo(PageResult.Outcome.NEXT);
        assertThat(edges(batch)).isBetween(1, edges(original) - 1);
        assertThat(corpora.findById(GEN).orElseThrow().networkProjectionId).isEqualTo(original);
        assertThat(small.prepare(GEN, 2, batch, first.checkpoint(), 1).commit()).isEqualTo(PageResult.discard());
        var changed = first.checkpoint().replace("\"crossK\":5", "\"crossK\":1");
        assertThat(small.prepare(GEN, 1, batch, changed, 1).commit()).isEqualTo(PageResult.discard());
        var next = jobs.network().prepare(GEN, 1, batch, first.checkpoint(), 1);
        var finished = tx.execute(ignored -> next.commit());
        assertThat(finished).isEqualTo(PageResult.complete());
        assertSameEdges(original, batch);
        assertThat(cache.misses.sum() + cache.hits.sum()).isZero();
        var head = corpora.findById(GEN).orElseThrow();
        assertThat(head.networkProjectionId).isEqualTo(batch);
        assertThat(head.networkAlgorithm).isEqualTo(NetworkBuildStore.ALGORITHM);
        var reusable = jobs.network().store().load(GEN, 1).orElseThrow();
        assertThat(reusable.prior()).hasSize(edges(batch));
        assertThat(reusable.vectors()).isEmpty();
        jdbc.update("update semantic_corpus set cross_k=1 where model_generation=?", GEN);
        assertThat(jobs.network().store().load(GEN, 1).orElseThrow().prior()).isEmpty();
    }

    @Test
    void retriesResidentNetworkWithSmallerSourcePagesAndFullCandidateScans() {
        populate(12, 20, 64);
        var original = run(SemanticTaskType.NETWORK, GEN, 1);
        var batch = UUID.randomUUID();
        var network = jobs.network();
        assertThat(network.store().load(GEN, 1)).isPresent();
        // The first execution lost its lease before commit. Its redelivery has no checkpoint.
        var retry = network.prepare(GEN, 1, batch, null, 2);
        var result = tx.execute(ignored -> retry.commit());
        assertThat(result.outcome()).isEqualTo(PageResult.Outcome.NEXT);
        assertThat(edges(batch)).isBetween(1, edges(original) - 1);
        int cap = json.readValue(result.checkpoint(), NetworkProjection.Progress.class).sourceCap();
        assertThat(cap).isGreaterThan(1);
        int pages = 1;
        while (result.outcome() == PageResult.Outcome.NEXT) {
            assertThat(corpora.findById(GEN).orElseThrow().networkProjectionId).isEqualTo(original);
            int attempt = pages == 1 ? 2 : 1;
            var next = network.prepare(GEN, 1, batch, result.checkpoint(), attempt);
            result = tx.execute(ignored -> next.commit());
            if (result.outcome() == PageResult.Outcome.NEXT) {
                var progress = json.readValue(result.checkpoint(), NetworkProjection.Progress.class);
                assertThat(progress.sourceCap()).isEqualTo(cap / 2);
            }
            assertThat(++pages).isLessThan(20);
        }
        assertThat(pages).isGreaterThan(3);
        assertThat(result).isEqualTo(PageResult.complete());
        assertThat(corpora.findById(GEN).orElseThrow().networkProjectionId).isEqualTo(batch);
        assertSameEdges(original, batch);
    }

    private NetworkProjection limited(int budget) {
        var settings = new SemanticSettings(new MockEnvironment()
                .withProperty("SEMANTIC_NETWORK_MEMORY_MB", Integer.toString(budget)));
        var store = new NetworkBuildStore(jdbc, settings, corpora);
        var proxied = context.getAutowireCapableBeanFactory().initializeBean(store, "limitedNetworkBuildStore");
        return new NetworkProjection(corpora, settings, source, json, (NetworkBuildStore) proxied, matrix);
    }

    private void comparePaged(UUID graph, int budget) {
        var network = limited(budget);
        var batch = UUID.randomUUID();
        int pages = 0;
        String checkpoint = null;
        long start = System.nanoTime();
        PageResult page;
        do {
            var work = network.prepare(GEN, 1, batch, checkpoint, 1);
            page = tx.execute(ignored -> work.commit());
            checkpoint = page.checkpoint();
            pages++;
        } while (page.outcome() == PageResult.Outcome.NEXT);
        long elapsed = (System.nanoTime() - start) / 1000000;
        assertThat(page.outcome()).isEqualTo(PageResult.Outcome.COMPLETE);
        assertThat(pages).isGreaterThan(1);
        assertSameEdges(graph, batch);
        System.out.printf("Network paged: %d MiB, %d pages, %d edges, %d ms%n", budget, pages, edges(batch), elapsed);
    }

    @Test
    void rollsBackCandidateAndPointerAndFencesGenerationChanges() {
        project(a, List.of(1f, 0f), List.of(.8f, .6f));
        project(b, List.of(1f, 0f), List.of(0f, 1f));
        var published = run(SemanticTaskType.NETWORK, GEN);
        var batch = UUID.randomUUID();
        var prepared = jobs.network().prepare(GEN, 2, batch, null, 1);
        tx.executeWithoutResult(status -> {
            assertThat(prepared.commit()).isEqualTo(PageResult.complete());
            assertThat(edges(batch)).isPositive();
            status.setRollbackOnly();
        });
        assertThat(edges(batch)).isZero();
        assertThat(corpora.findById(GEN).orElseThrow().networkProjectionId).isEqualTo(published);
        when(source.currentGeneration()).thenReturn("replacement");
        tx.executeWithoutResult(ignored -> prepared.commit());
        assertThat(edges(batch)).isZero();
        assertThat(corpora.findById(GEN).orElseThrow().networkProjectionId).isEqualTo(published);
    }

    @Test
    void bulkPublishesAllFamiliesAndReconcilesTheRemovedCourse() {
        boolean large = Boolean.getBoolean("semantic.largeFixture");
        int courses = large ? 100 : 12;
        int sections = large ? 50 : 20;
        int dimensions = large ? 1024 : 64;
        populate(courses, sections, dimensions);
        long start = System.nanoTime();
        var graph = run(SemanticTaskType.NETWORK, GEN, 1);
        long built = System.nanoTime();
        assertThat(edges(graph)).isGreaterThan(2048);
        assertThat(corpora.findById(GEN).orElseThrow().networkAlgorithm).isEqualTo(NetworkBuildStore.ALGORITHM);
        assertThat(jdbc.queryForList("""
                select distinct neighbor_family from semantic_network_neighbor where network_projection_id=?
                """, String.class, graph)).containsExactlyInAnyOrder("COURSE", "SECTION_LOCAL", "SECTION_CROSS");
        compareCrossSample(graph, large);
        comparePaged(graph, large ? 32 : 1);
        jdbc.update("update semantic_vector_projection set valid_until=2 where course_id=md5('1')::uuid");
        long beforeRemoval = System.nanoTime();
        var removed = run(SemanticTaskType.NETWORK, GEN, 2);
        long finished = System.nanoTime();
        assertThat(jdbc.queryForObject("""
                select count(*) from semantic_network_neighbor where network_projection_id=? and
                (split_part(source_node_key,':',2)::uuid=md5('1')::uuid
                or split_part(target_node_key,':',2)::uuid=md5('1')::uuid)
                """, Integer.class, removed)).isZero();
        jdbc.update("update semantic_corpus set network_algorithm=null");
        var full = run(SemanticTaskType.NETWORK, GEN, 2);
        assertSameEdges(removed, full);
        if (large) {
            System.out.printf("Network fixture: %d nodes, %d edges, full %d ms, removal %d ms%n",
                    courses * (sections + 1), edges(graph), (built - start) / 1000000, (finished - beforeRemoval) / 1000000);
        }
    }

    private void assertSameEdges(UUID expected, UUID actual) {
        assertThat(edges(actual)).isEqualTo(edges(expected)).isPositive();
        assertThat(jdbc.queryForObject("""
                select count(*) from (
                  select neighbor_family,source_node_key,target_node_key,rank,similarity
                  from semantic_network_neighbor where network_projection_id=?
                  except all
                  select neighbor_family,source_node_key,target_node_key,rank,similarity
                  from semantic_network_neighbor where network_projection_id=?
                ) diff
                """, Integer.class, expected, actual)).isZero();
    }

    private void compareCrossSample(UUID projection, boolean report) {
        var sample = jdbc.queryForMap("""
                with nodes as materialized (
                  select p.node_key,p.course_id,v.embedding from semantic_vector_projection p
                  join semantic_vector_value v using(vector_digest)
                  where p.model_generation=? and p.valid_until is null and p.section_id is not null
                ), reference as (
                  select s.node_key src,n.target,n.score,
                         row_number() over(partition by s.node_key order by n.score desc,n.target) pos
                  from (select * from nodes order by md5(node_key) limit 32) s
                  cross join lateral (
                    select p.node_key target,1-(s.embedding <=> p.embedding) score
                    from nodes p where p.course_id<>s.course_id order by score desc,target limit 5
                  ) n where n.score>=0.65
                )
                select count(*) total,count(e.target_node_key) hits,count(*) filter(where r.pos=e.rank) same_rank,
                       max(abs(r.score-e.similarity)) max_error
                from reference r left join semantic_network_neighbor e
                on e.network_projection_id=? and e.neighbor_family='SECTION_CROSS'
                and e.source_node_key=r.src and e.target_node_key=r.target
                """, GEN, projection);
        assertThat(sample.get("total")).isEqualTo(160L);
        // This well-separated fixture tolerates near-ties at the cutoff.
        assertThat((Long) sample.get("hits")).isGreaterThanOrEqualTo(152L);
        assertThat((Double) sample.get("max_error")).isLessThan(0.00002);
        if (report) {
            System.out.println("Network sample vs pgvector " + sample);
        }
    }

    private void populate(int courses, int sections, int dimensions) {
        tx.executeWithoutResult(ignored -> {
            jdbc.update("insert into semantic_corpus(model_generation,corpus_revision) values (?,2)", GEN);
            jdbc.execute("select setseed(0.130)");
            jdbc.update("""
                    create temporary table fixture on commit drop as
                    select c,i,md5(c::text)::uuid course_id,md5((c+150)::text)::uuid content_id,
                      case when i>0 then md5((c*1000+i)::text)::uuid end section_id,
                      md5(c||'-'||i) vector_digest
                    from generate_series(1,?) c, generate_series(0,?) i
                    """, courses, sections);
            jdbc.update("""
                    insert into semantic_vector_value(vector_digest,model_generation,dimensions,embedding,source_count)
                    select vector_digest,?,?,l2_normalize(array(select
                      (case when j%10=(i+c)%10 then 2 else 0 end + 1 + random() - 0.5)::real
                      from generate_series(1,?) j)::vector),1 from fixture
                    """, GEN, dimensions, dimensions);
            jdbc.update("""
                    insert into semantic_vector_projection(model_generation,valid_from,node_key,course_id,content_id,
                      publication_epoch,section_id,chapter_id,vector_digest)
                    select ?,1,case when i=0 then 'COURSE:'||course_id else 'SECTION:'||course_id||':'||section_id end,
                      course_id,content_id,1,section_id,case when i>0 then course_id end,vector_digest from fixture
                    """, GEN);
        });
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
        var other = UUID.randomUUID();
        cache.put(account, "query", hits);
        assertThat(cache.read(other, "query")).isNull();
        cache.put(other, "query", List.of());
        assertThat(cache.read(account, "query")).isEqualTo(hits);
        profiles.clear(account);
        assertThat(cache.read(account, "query")).isNull();
        assertThat(cache.read(other, "query")).isEmpty();
        cache.put(account, "query", hits);
        assertThat(cache.read(account, "query")).isEqualTo(hits);
    }

    @Test
    void boundsRecommendationRowsAndKeysPerAccount() {
        var hit = new Neighbor("COURSE:" + a.courseId(), "digest", .8);
        cache.put(account, "oversize", java.util.Collections.nCopies(21, hit));
        assertThat(cache.read(account, "oversize")).isNull();
        for (int i = 0; i < 65; i++) {
            cache.put(account, "key" + i, List.of(hit));
        }
        assertThat(cache.read(account, "key63")).containsExactly(hit);
        assertThat(cache.read(account, "key64")).isNull();
        var other = UUID.randomUUID();
        cache.put(other, "key64", List.of(hit));
        assertThat(cache.read(other, "key64")).containsExactly(hit);
    }

    @Test
    void enforcesCacheCapacityAndKeepsFirstTtlOnDuplicateAdmission() {
        var settings = new SemanticSettings(new MockEnvironment().withProperty("SEMANTIC_QUERY_CACHE_MAX_KEYS", "1"));
        try (var connection = client.connect()) {
            var bounded = new PersonalRecommendationCache(connection, settings, database, json);
            var hits = List.of(new Neighbor("COURSE:" + a.courseId(), "digest", .8));
            bounded.put(account, "first", hits);
            String first = database + ":{semantic-v1}:" + PersonalRecommendationCache.owner(account) + ":first";
            long ttl = connection.sync().pttl(first);
            bounded.put(account, "first", List.of());
            bounded.put(account, "second", hits);
            assertThat(connection.sync().pttl(first)).isPositive().isLessThanOrEqualTo(ttl);
            assertThat(bounded.read(account, "first")).isEqualTo(hits);
            assertThat(bounded.read(account, "second")).isNull();
            assertThat(bounded.skipped.sum()).isEqualTo(2);
            connection.sync().set(first, "bad json");
            assertThat(bounded.read(account, "first")).isNull();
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
            var work = jobs.prepare(type, key, GEN, revision, batch, checkpoint, 1);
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
