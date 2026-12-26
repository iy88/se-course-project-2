package io.github.iy88.project2.semantic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort.CourseEntry;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort.Section;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.Locator;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.SourceChunk;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.SourceManifestRef;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.SourceManifestUnavailable;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.SourcePage;
import io.github.iy88.project2.semantic.async.PageResult;
import io.github.iy88.project2.semantic.async.PreparedPage;
import io.github.iy88.project2.semantic.async.SemanticDirty;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import org.flywaydb.core.Flyway;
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
class VectorSourceRecoveryIT {
    private static final String GEN = "semantic-recovery-fixture";

    @Test
    void keepsThePublishedCourseAndItsNeighborsUntilTheExistingVectorsAreReadableAgain() throws Exception {
        var props = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(System.getProperty("it.dbInitEnvFile")))) {
            props.load(reader);
        }
        String url = props.getProperty("DATABASE_URL");
        assertThat(url).matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/[a-zA-Z0-9_]+");
        var admin = new JdbcTemplate(dataSource(url, props));
        String database = "semantic_source_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE " + database);
        try (var context = new AnnotationConfigApplicationContext()) {
            var data = dataSource(url.substring(0, url.lastIndexOf('/') + 1) + database, props);
            var flyway = Flyway.configure().dataSource(data).load();
            assertThat(flyway.migrate().migrationsExecuted).isEqualTo(14);
            assertThat(flyway.migrate().migrationsExecuted).isZero();
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("semantic-recovery",
                    Map.of("spring.jpa.hibernate.ddl-auto", "none", "spring.flyway.enabled", "false")));
            context.registerBean("dataSource", javax.sql.DataSource.class, () -> data);
            context.register(Config.class);
            context.refresh();
            checkRecovery(new JdbcTemplate(data), context.getBean(Corpora.class),
                    new TransactionTemplate(context.getBean(PlatformTransactionManager.class)));
        } finally {
            admin.execute("DROP DATABASE " + database + " WITH (FORCE)");
        }
    }

    private static void checkRecovery(JdbcTemplate jdbc, Corpora corpora, TransactionTemplate tx) {
        var source = mock(SemanticSourcePort.class);
        var catalog = mock(SemanticCourseCatalogPort.class);
        var dirty = mock(SemanticDirty.class);
        var json = JsonMapper.builder().build();
        var settings = new SemanticSettings(new MockEnvironment());
        var index = new VectorIndex(jdbc);
        var vectors = new VectorProjection(source, catalog, index, corpora, dirty, settings, json);
        var matrix = new MatrixNeighbors(settings);
        try {
            var networks = new NetworkProjection(corpora, settings, source, json,
                    new NetworkBuildStore(jdbc, settings, corpora), matrix);
            exerciseRecovery(jdbc, corpora, tx, source, catalog, dirty, index, vectors, networks);
        } finally {
            matrix.close();
        }
    }

    private static void exerciseRecovery(JdbcTemplate jdbc, Corpora corpora, TransactionTemplate tx,
            SemanticSourcePort source, SemanticCourseCatalogPort catalog, SemanticDirty dirty, VectorIndex index,
            VectorProjection vectors, NetworkProjection networks) {
        when(source.currentGeneration()).thenReturn(GEN);
        CourseEntry a = course();
        CourseEntry b = course();
        var initial = fixture(source, catalog, a, "a1", List.of(0.8f, 0.6f));
        fixture(source, catalog, b, "b1", List.of(1f, 0f));
        project(vectors, tx, a);
        project(vectors, tx, b);
        var originalNetwork = UUID.randomUUID();
        assertThat(commit(tx, networks.prepare(GEN, 2, originalNetwork, null, 1))).isEqualTo(PageResult.complete());
        assertThat(similarities(jdbc, originalNetwork)).hasSize(2)
                .allSatisfy(value -> assertThat(value).isBetween(.79, .81));

        clearInvocations(dirty);
        when(source.freezePublishedVectorManifest(a.courseId(), GEN)).thenThrow(new SourceManifestUnavailable());
        assertThat(commit(tx, vectors.prepare(a.courseId().toString(), null))).isEqualTo(PageResult.unavailable());
        doReturn(Optional.empty()).when(source).freezePublishedVectorManifest(a.courseId(), GEN);
        assertThat(commit(tx, vectors.prepare(a.courseId().toString(), null))).isEqualTo(PageResult.unavailable());

        when(source.freezePublishedVectorManifest(a.courseId(), GEN)).thenReturn(Optional.of(initial));
        var start = commit(tx, vectors.prepare(a.courseId().toString(), null));
        var finalPage = vectors.prepare(a.courseId().toString(), start.checkpoint());
        when(source.freezePublishedVectorManifest(a.courseId(), GEN)).thenThrow(new SourceManifestUnavailable());
        assertThat(commit(tx, finalPage)).isEqualTo(PageResult.unavailable());
        doReturn(Optional.of(initial)).when(source).freezePublishedVectorManifest(a.courseId(), GEN);
        doThrow(new SourceManifestUnavailable()).when(source).readFrozenVectorPage(initial, null, 64);
        assertThat(commit(tx, vectors.prepare(a.courseId().toString(), start.checkpoint())))
                .isEqualTo(PageResult.unavailable());
        var oldHead = corpora.findById(GEN).orElseThrow();
        assertThat(oldHead.corpusRevision).isEqualTo(2);
        assertThat(oldHead.networkProjectionId).isEqualTo(originalNetwork);
        assertThat(index.byCourses(GEN, 2, List.of(a.courseId()))).hasSize(2);
        assertThat(similarities(jdbc, originalNetwork)).hasSize(2);
        verifyNoInteractions(dirty);

        var revision = new CourseEntry(a.courseId(), UUID.randomUUID(), 2, a.title(), a.intro(),
                a.coverUrl(), a.categoryId(), a.categoryName(), a.tagIds(), a.firstPublishedAt(), a.sections());
        when(catalog.readCurrent(List.of(a.courseId()))).thenReturn(List.of(revision));
        assertThat(commit(tx, vectors.prepare(a.courseId().toString(), start.checkpoint())))
                .isEqualTo(PageResult.discard());

        fixture(source, catalog, a, "a1", List.of(0.8f, 0.6f));
        assertThat(commit(tx, vectors.prepare(a.courseId().toString(), start.checkpoint())))
                .isEqualTo(PageResult.complete());
        assertThat(corpora.findById(GEN).orElseThrow().corpusRevision).isEqualTo(2);
        verifyNoInteractions(dirty);

        doThrow(new SourceManifestUnavailable()).when(source).readFrozenVectorPage(initial, null, 64);
        fixture(source, catalog, a, "a-recovered", List.of(1f, 0f));
        assertThat(commit(tx, vectors.prepare(a.courseId().toString(), start.checkpoint())))
                .isEqualTo(PageResult.discard());
        when(source.currentGeneration()).thenReturn("new-generation");
        assertThat(commit(tx, vectors.prepare(a.courseId().toString(), start.checkpoint())))
                .isEqualTo(PageResult.discard());
        when(source.currentGeneration()).thenReturn(GEN);
        project(vectors, tx, a);
        var recoveredNetwork = UUID.randomUUID();
        assertThat(commit(tx, networks.prepare(GEN, 3, recoveredNetwork, null, 1))).isEqualTo(PageResult.complete());
        assertThat(corpora.findById(GEN).orElseThrow().networkProjectionId).isEqualTo(recoveredNetwork);
        assertThat(similarities(jdbc, recoveredNetwork)).containsExactly(1.0, 1.0);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.model_task", Long.class)).isZero();
    }

    private static List<Double> similarities(JdbcTemplate jdbc, UUID projection) {
        return jdbc.queryForList("""
                SELECT similarity FROM public.semantic_network_neighbor
                WHERE network_projection_id = ? AND neighbor_family = 'COURSE'
                """, Double.class, projection);
    }

    private static SourceManifestRef fixture(SemanticSourcePort source, SemanticCourseCatalogPort catalog,
            CourseEntry course, String digest, List<Float> embedding) {
        when(catalog.readCurrent(List.of(course.courseId()))).thenReturn(List.of(course));
        var ref = new SourceManifestRef(course.courseId(), course.contentId(), course.publicationEpoch(),
                GEN, digest, digest, 1, 2);
        doReturn(Optional.of(ref)).when(source).freezePublishedVectorManifest(course.courseId(), GEN);
        var section = course.sections().getFirst();
        var page = new SourcePage(ref, List.of(new SourceChunk("body", "SECTION_BODY",
                new Locator(section.chapterId(), section.sectionId()), digest, embedding)), null, true);
        doReturn(page).when(source).readFrozenVectorPage(ref, null, 64);
        return ref;
    }

    private static CourseEntry course() {
        return new CourseEntry(UUID.randomUUID(), UUID.randomUUID(), 1, "course", "", null, null, null,
                List.of(), Instant.EPOCH, List.of(new Section(UUID.randomUUID(), "chapter", UUID.randomUUID(), "section")));
    }

    private static void project(VectorProjection vectors, TransactionTemplate tx, CourseEntry course) {
        String key = course.courseId().toString();
        var freeze = commit(tx, vectors.prepare(key, null));
        assertThat(freeze.outcome()).isEqualTo(PageResult.Outcome.NEXT);
        assertThat(commit(tx, vectors.prepare(key, freeze.checkpoint()))).isEqualTo(PageResult.complete());
    }

    private static PageResult commit(TransactionTemplate tx, PreparedPage work) {
        return tx.execute(ignored -> work.commit());
    }

    private static PGSimpleDataSource dataSource(String url, Properties props) {
        var source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(props.getProperty("DATABASE_USERNAME"));
        source.setPassword(props.getProperty("DATABASE_PASSWORD"));
        return source;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableJpaRepositories(basePackageClasses = Corpora.class)
    @EntityScan(basePackageClasses = Corpus.class)
    static class Config { }
}
