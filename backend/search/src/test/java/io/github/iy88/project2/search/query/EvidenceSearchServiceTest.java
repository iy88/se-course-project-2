package io.github.iy88.project2.search.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.evidence.EvidenceSnapshotStore;
import io.github.iy88.project2.search.index.ActiveScopeReader;
import io.github.iy88.project2.search.index.GenerationReader;
import io.github.iy88.project2.search.index.IndexExecutionStore;
import io.github.iy88.project2.search.index.IndexGeneration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class EvidenceSearchServiceTest {
    private static final UUID COURSE = UUID.fromString("20000000-0000-4000-8000-000000000001");
    private static final UUID CONTENT = UUID.fromString("20000000-0000-4000-8000-000000000002");
    private static final UUID SECTION = UUID.fromString("20000000-0000-4000-8000-000000000003");
    private static final UUID MATERIAL = UUID.fromString("20000000-0000-4000-8000-000000000004");
    private static final UUID VERSION = UUID.fromString("20000000-0000-4000-8000-000000000005");
    private static final UUID FILE = UUID.fromString("20000000-0000-4000-8000-000000000006");
    private static final String GENERATION = "gen-1";
    private static final String SCOPE = "scope-m";
    private CoursePorts courses;
    private MaterialPorts materials;
    private MaterialPorts.CourseActivation activations;
    private SearchProjection projection;
    private GenerationReader generations;
    private ActiveScopeReader scopes;
    private EvidenceSnapshotStore snapshots;
    private EvidenceSearchService service;
    private final CoursePorts.ActiveCourse activeCourse = new CoursePorts.ActiveCourse(COURSE, CONTENT, 1L,
            Instant.parse("2026-12-01T00:00:00Z"), null, List.of());
    private final MaterialPorts.ActiveMaterial activeMaterial = new MaterialPorts.ActiveMaterial(MATERIAL,
            VERSION, 3L, 2L, "fingerprint", "资料标题");
    private final IndexExecutionStore.ActiveScope activeScope = new IndexExecutionStore.ActiveScope(VERSION,
            2L, 1L, GENERATION, 3, SCOPE);

    @BeforeEach
    void setUp() {
        courses = mock(CoursePorts.class);
        materials = mock(MaterialPorts.class, withSettings().extraInterfaces(MaterialPorts.CourseActivation.class));
        activations = (MaterialPorts.CourseActivation) materials;
        projection = mock(SearchProjection.class);
        generations = mock(GenerationReader.class);
        snapshots = mock(EvidenceSnapshotStore.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        when(courses.publishedBindings(org.mockito.ArgumentMatchers.anyInt())).thenCallRealMethod();
        when(courses.browse(any(CoursePorts.BrowseFilter.class))).thenReturn(new CoursePorts.BrowsePage(
                List.of(new CoursePorts.BrowseCourse(activeCourse, "课程", "简介", null)), null));
        when(courses.activeProjection(List.of(COURSE), List.of())).thenReturn(
                new CoursePorts.ActiveProjection(List.of(activeCourse),
                        List.of(new CoursePorts.Binding(UUID.randomUUID(),
                                new CoursePorts.SectionContext(COURSE, CONTENT, SECTION), MATERIAL)),
                        List.of(), List.of()));
        when(materials.activeProjection(List.of(MATERIAL))).thenReturn(List.of(activeMaterial));
        when(activations.lockForEvidence(any())).thenReturn(Optional.of(List.of(
                new MaterialPorts.ActivationEvidence(
                        new MaterialPorts.ActivationTarget(MATERIAL, null, null), activeMaterial, FILE))));
        when(generations.active()).thenReturn(Optional.of(new IndexGeneration(GENERATION, "embed-model", 3,
                "idx", "ACTIVE")));
        scopes = new ActiveScopeReader() {
            @Override
            public Map<UUID, IndexExecutionStore.ActiveScope> activeScopeDetails(PublicationPort.Kind kind,
                    Collection<UUID> subjectIds) {
                return Map.of(MATERIAL, activeScope);
            }

            @Override
            public Map<UUID, IndexExecutionStore.ActiveScope> verifiedScopes(PublicationPort.Kind kind,
                    Map<UUID, ExpectedScope> expected) {
                if (kind == PublicationPort.Kind.COURSE) {
                    return Map.of(COURSE, new IndexExecutionStore.ActiveScope(CONTENT, 1L, 1L,
                            GENERATION, 3, "scope-course"));
                }
                return Map.of(MATERIAL, activeScope);
            }
        };
        service = new EvidenceSearchService(courses, materials, projection, generations, scopes, snapshots);
    }

    @Test
    void sectionWithoutMaterialReadsOnlyItsBodyAndRestoresThePublishedSnapshot() {
        UUID section = UUID.randomUUID();
        var scope = new EvidenceSearchPort.Scope(COURSE, section, null);
        var ref = new EvidenceSearchPort.SectionRef(COURSE, CONTENT, section, "SECTION_BODY",
                1L, GENERATION, "scope-course", "body-1");
        var passage = new EvidenceSearchPort.SectionPassage(ref, "第一章", "PG 正文");
        var hit = new SearchProjection.Hit("id", "body-1", "SECTION_BODY", COURSE.toString(),
                CONTENT.toString(), section.toString(), null, null, "", "ES 正文", "", "", "", 1.0);
        when(projection.bm25(eq("idx"), any())).thenReturn(List.of(hit));
        when(snapshots.findSectionSnapshot(ref)).thenReturn(Optional.of(passage));
        var result = service.searchByChannel(new EvidenceSearchPort.Query("问题", new float[] {1, 0, 0},
                scope, 10));
        assertThat(result.sections().getFirst().hits()).containsExactly(passage);
        var filter = org.mockito.ArgumentCaptor.forClass(SearchProjection.Query.class);
        verify(projection).knn(eq("idx"), filter.capture());
        assertThat(filter.getValue().sectionId()).isEqualTo(section.toString());
        assertThat(service.restoreSections(scope, List.of(ref))).containsExactly(passage);
        assertThatThrownBy(() -> service.restoreSections(
                new EvidenceSearchPort.Scope(COURSE, SECTION, null), List.of(ref)))
                .isInstanceOf(EvidenceSearchPort.Unavailable.class);
    }

    @Test
    void directCourseBindingIsEligibleForCourseButNotSection() {
        when(courses.activeProjection(List.of(COURSE), List.of())).thenReturn(
                new CoursePorts.ActiveProjection(List.of(activeCourse),
                        List.of(new CoursePorts.Binding(UUID.randomUUID(),
                                new CoursePorts.SectionContext(COURSE, CONTENT, null), MATERIAL)),
                        List.of(), List.of()));
        var scope = new EvidenceSearchPort.Scope(COURSE, null, null);
        service.searchByChannel(new EvidenceSearchPort.Query("问题", new float[] {1, 0, 0}, scope, 10));
        var filter = org.mockito.ArgumentCaptor.forClass(SearchProjection.Query.class);
        verify(projection, org.mockito.Mockito.times(2)).bm25(eq("idx"), filter.capture());
        assertThat(filter.getAllValues()).extracting(SearchProjection.Query::sectionId).containsOnlyNulls();
        assertThat(filter.getAllValues()).anySatisfy(item -> assertThat(item.documentKinds())
                .containsExactlyInAnyOrder("COURSE_METADATA", "COURSE_OUTLINE", "SECTION_BODY"));
        assertThatThrownBy(() -> service.searchByChannel(new EvidenceSearchPort.Query("问题",
                new float[] {1, 0, 0}, new EvidenceSearchPort.Scope(COURSE, SECTION, VERSION), 10)))
                .isInstanceOf(EvidenceSearchPort.Unavailable.class);
    }

    @Test
    void returnsVerifiedPgSnapshotTextAndLocatorInsteadOfProjectionBody() {
        SearchProjection.Hit keyword = hit("doc-1", "chunk-1", "ES BODY", 1.0);
        SearchProjection.Hit semantic = hit("doc-2", "chunk-2", "OTHER ES BODY", 0.9);
        when(projection.bm25(eq("idx"), any(SearchProjection.Query.class))).thenReturn(List.of(keyword));
        when(projection.knn(eq("idx"), any(SearchProjection.Query.class))).thenReturn(List.of(keyword, semantic));
        EvidenceSearchPort.Locator locator = new EvidenceSearchPort.Locator("p=3", 0, 8);
        EvidenceSnapshotStore.Row first = new EvidenceSnapshotStore.Row(MATERIAL, VERSION, FILE, 3L,
                "chunk-1", "快照标题", "PG 正文一", locator, List.of());
        EvidenceSnapshotStore.Row second = new EvidenceSnapshotStore.Row(MATERIAL, VERSION, FILE, 3L,
                "chunk-2", "快照标题二", "PG 正文二", locator, List.of());
        when(snapshots.findMaterialSnapshot(MATERIAL, VERSION, 2L, GENERATION, "chunk-1"))
                .thenReturn(Optional.of(first));
        when(snapshots.findMaterialSnapshot(MATERIAL, VERSION, 2L, GENERATION, "chunk-2"))
                .thenReturn(Optional.of(second));

        EvidenceSearchPort.ChannelResults result = service.searchByChannel(new EvidenceSearchPort.Query("问题",
                new float[] {1f, 0f, 0f}, EvidenceSearchPort.Scope.all(), 10));

        List<EvidenceSearchPort.Evidence> evidence = result.channels().stream()
                .flatMap(channel -> channel.hits().stream())
                .map(EvidenceSearchPort.ChannelHit::evidence).distinct().toList();
        verify(snapshots).materialSnapshots(List.of(
                new EvidenceSnapshotStore.Key(MATERIAL, VERSION, 2L, GENERATION, "chunk-1"),
                new EvidenceSnapshotStore.Key(MATERIAL, VERSION, 2L, GENERATION, "chunk-2")));
        assertThat(evidence).hasSize(2);
        assertThat(evidence).allSatisfy(item -> {
            assertThat(item.modelGeneration()).isEqualTo(GENERATION);
            assertThat(item.scopeKey()).isEqualTo(SCOPE);
            assertThat(item.publicationEpoch()).isEqualTo(2L);
            assertThat(item.sourceRevision()).isEqualTo(3L);
            assertThat(item.materialFileId()).isEqualTo(FILE);
        });
        assertThat(evidence).extracting(EvidenceSearchPort.Evidence::text)
                .containsExactlyInAnyOrder("PG 正文一", "PG 正文二");
        EvidenceSearchPort.RankedChannel bm25 = result.channels().get(0);
        assertThat(bm25.channel()).isEqualTo(EvidenceSearchPort.Channel.BM25);
        assertThat(bm25.hits()).extracting(EvidenceSearchPort.ChannelHit::rank).containsExactly(1);
        assertThat(bm25.hits().getFirst().evidence().locator().unitRef()).isEqualTo("p=3");
        EvidenceSearchPort.RankedChannel knn = result.channels().get(1);
        assertThat(knn.channel()).isEqualTo(EvidenceSearchPort.Channel.KNN);
        assertThat(knn.hits()).extracting(hit -> hit.evidence().chunkKey())
                .containsExactly("chunk-1", "chunk-2");
        assertThat(knn.hits()).extracting(EvidenceSearchPort.ChannelHit::rank).containsExactly(1, 2);

        ArgumentCaptor<SearchProjection.Query> captured = ArgumentCaptor.forClass(
                SearchProjection.Query.class);
        verify(projection).bm25(eq("idx"), captured.capture());
        assertThat(captured.getValue().documentKinds()).isEqualTo(Set.of("MATERIAL"));
        assertThat(captured.getValue().scopes()).containsExactly(SCOPE);
        assertThat(captured.getValue().modelGeneration()).isEqualTo(GENERATION);
    }

    @Test
    void failsClosedWhenVerifiedProjectionHitHasNoPostgresSnapshot() {
        when(projection.bm25(eq("idx"), any(SearchProjection.Query.class)))
                .thenReturn(List.of(hit("doc-1", "chunk-1", "ES BODY", 1.0)));
        when(projection.knn(eq("idx"), any(SearchProjection.Query.class))).thenReturn(List.of());
        when(snapshots.findMaterialSnapshot(MATERIAL, VERSION, 2L, GENERATION, "chunk-1"))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.searchByChannel(new EvidenceSearchPort.Query("问题",
                new float[] {1f, 0f, 0f}, EvidenceSearchPort.Scope.all(), 10)))
                .isInstanceOf(EvidenceSearchPort.Unavailable.class)
                .hasMessageContaining("snapshot");
    }

    @Test
    void channelSearchReturnsSeparateBm25AndKnnRanksAndActiveTarget() {
        SearchProjection.Hit keywordOne = hit("doc-1", "chunk-1", "ES 1", 1.0);
        SearchProjection.Hit keywordTwo = hit("doc-2", "chunk-2", "ES 2", 0.8);
        SearchProjection.Hit semanticOne = hit("doc-2", "chunk-2", "ES 2", 0.9);
        SearchProjection.Hit semanticTwo = hit("doc-3", "chunk-3", "ES 3", 0.7);
        when(projection.bm25(eq("idx"), any(SearchProjection.Query.class)))
                .thenReturn(List.of(keywordOne, keywordTwo));
        when(projection.knn(eq("idx"), any(SearchProjection.Query.class)))
                .thenReturn(List.of(semanticOne, semanticTwo));
        EvidenceSearchPort.Locator locator = new EvidenceSearchPort.Locator("p=3", 0, 4);
        for (int index = 1; index <= 3; index++) {
            String chunk = "chunk-" + index;
            when(snapshots.findMaterialSnapshot(MATERIAL, VERSION, 2L, GENERATION, chunk))
                    .thenReturn(Optional.of(new EvidenceSnapshotStore.Row(MATERIAL, VERSION, FILE, 3L,
                            chunk, "标题" + index, "PG 正文" + index, locator, List.of())));
        }

        EvidenceSearchPort.ChannelResults result = service.searchByChannel(
                new EvidenceSearchPort.Query("问题", new float[] {1f, 0f, 0f},
                        EvidenceSearchPort.Scope.all(), 2));

        assertThat(result.channels()).hasSize(2);
        EvidenceSearchPort.RankedChannel bm25 = result.channels().get(0);
        assertThat(bm25.channel()).isEqualTo(EvidenceSearchPort.Channel.BM25);
        assertThat(bm25.hits()).extracting(hit -> hit.evidence().chunkKey())
                .containsExactly("chunk-1", "chunk-2");
        assertThat(bm25.hits()).extracting(EvidenceSearchPort.ChannelHit::rank)
                .containsExactly(1, 2);
        EvidenceSearchPort.RankedChannel knn = result.channels().get(1);
        assertThat(knn.channel()).isEqualTo(EvidenceSearchPort.Channel.KNN);
        assertThat(knn.hits()).extracting(hit -> hit.evidence().chunkKey())
                .containsExactly("chunk-2", "chunk-3");
        assertThat(knn.hits().getFirst().evidence().text()).isEqualTo("PG 正文2");
        assertThat(service.activeEmbeddingTarget()).isEqualTo(
                new EvidenceSearchPort.EmbeddingTarget("embed-model", 3, "gen-1"));
    }

    @Test
    void failsClosedWhenEligibleMaterialHasNoVerifiedScope() {
        scopes = new ActiveScopeReader() {
            @Override
            public Map<UUID, IndexExecutionStore.ActiveScope> activeScopeDetails(PublicationPort.Kind kind,
                    Collection<UUID> subjectIds) {
                return Map.of();
            }

            @Override
            public Map<UUID, IndexExecutionStore.ActiveScope> verifiedScopes(PublicationPort.Kind kind,
                    Map<UUID, ExpectedScope> expected) {
                return Map.of();
            }
        };
        service = new EvidenceSearchService(courses, materials, projection, generations, scopes, snapshots);
        assertThatThrownBy(() -> service.searchByChannel(new EvidenceSearchPort.Query("问题",
                new float[] {1f, 0f, 0f}, EvidenceSearchPort.Scope.all(), 10)))
                .isInstanceOf(EvidenceSearchPort.Unavailable.class)
                .hasMessageContaining("scope");
    }

    @Test
    void unfilteredSectionWithoutBindingsReturnsEmptyNotSyntheticEvidence() {
        EvidenceSearchPort.ChannelResults result = service.searchByChannel(new EvidenceSearchPort.Query("问题",
                new float[] {1f, 0f, 0f},
                new EvidenceSearchPort.Scope(COURSE, UUID.randomUUID(), null), 10));
        assertThat(result.channels()).allSatisfy(channel -> assertThat(channel.hits()).isEmpty());
    }

    @Test
    void explicitMaterialVersionMustStillBeActive() {
        assertThatThrownBy(() -> service.searchByChannel(new EvidenceSearchPort.Query("问题",
                new float[] {1f, 0f, 0f},
                new EvidenceSearchPort.Scope(null, null, UUID.randomUUID()), 10)))
                .isInstanceOf(EvidenceSearchPort.Unavailable.class)
                .hasMessageContaining("eligible");
    }

    @Test
    void rejectsSnapshotIdentityMismatch() {
        when(projection.bm25(eq("idx"), any(SearchProjection.Query.class)))
                .thenReturn(List.of(hit("doc-1", "chunk-1", "ES BODY", 1.0)));
        when(projection.knn(eq("idx"), any(SearchProjection.Query.class))).thenReturn(List.of());
        when(snapshots.findMaterialSnapshot(MATERIAL, VERSION, 2L, GENERATION, "chunk-1"))
                .thenReturn(Optional.of(new EvidenceSnapshotStore.Row(MATERIAL, UUID.randomUUID(), FILE, 3L,
                        "chunk-1", "t", "body", new EvidenceSearchPort.Locator("p=1", 0, 1), List.of())));
        assertThatThrownBy(() -> service.searchByChannel(new EvidenceSearchPort.Query("问题",
                new float[] {1f, 0f, 0f}, EvidenceSearchPort.Scope.all(), 10)))
                .isInstanceOf(EvidenceSearchPort.Unavailable.class)
                .hasMessageContaining("snapshot");
    }

    @Test
    void projectionFailureFailsClosed() {
        when(projection.bm25(eq("idx"), any(SearchProjection.Query.class)))
                .thenThrow(new IllegalStateException("es down"));
        assertThatThrownBy(() -> service.searchByChannel(new EvidenceSearchPort.Query("问题",
                new float[] {1f, 0f, 0f}, EvidenceSearchPort.Scope.all(), 10)))
                .isInstanceOf(EvidenceSearchPort.Unavailable.class);
    }

    @Test
    void revalidatesExactEvidenceVersionFileScopeAndSnapshot() {
        EvidenceSearchPort.Locator locator = new EvidenceSearchPort.Locator("p=3", 0, 8);
        EvidenceSearchPort.Evidence evidence = evidence(locator, "chunk-1", "PG 正文一");
        when(snapshots.findMaterialSnapshot(MATERIAL, VERSION, 2L, GENERATION, "chunk-1"))
                .thenReturn(Optional.of(new EvidenceSnapshotStore.Row(MATERIAL, VERSION, FILE, 3L,
                        "chunk-1", "快照标题", "PG 正文一", locator, List.of())));
        EvidenceSearchPort.Revalidation request = new EvidenceSearchPort.Revalidation(
                EvidenceSearchPort.Scope.all(), List.of(evidence));

        assertThat(service.lockEvidenceInTx(request).state())
                .isEqualTo(EvidenceSearchPort.ValidationState.VALID);
        assertThat(service.validateLockedEvidenceInTx(request).state())
                .isEqualTo(EvidenceSearchPort.ValidationState.VALID);
    }

    @Test
    void rejectsEvidenceWhenMaterialVersionIsReplacedDuringOutboundRevalidation() {
        UUID replacementVersion = UUID.randomUUID();
        UUID replacementFile = UUID.randomUUID();
        when(activations.lockForEvidence(any())).thenReturn(Optional.of(List.of(
                new MaterialPorts.ActivationEvidence(
                        new MaterialPorts.ActivationTarget(MATERIAL, null, null),
                        new MaterialPorts.ActiveMaterial(MATERIAL, replacementVersion, 3L, 2L,
                                "fingerprint", "资料标题"), replacementFile))));
        EvidenceSearchPort.Evidence evidence = evidence(
                new EvidenceSearchPort.Locator("p=3", 0, 8), "chunk-1", "PG 正文一");

        EvidenceSearchPort.ValidationResult result = service.lockEvidenceInTx(
                new EvidenceSearchPort.Revalidation(EvidenceSearchPort.Scope.all(), List.of(evidence)));

        assertThat(result.state()).isEqualTo(EvidenceSearchPort.ValidationState.INVALID);
    }

    @Test
    void rejectsEvidenceWhenScopeGenerationOrSnapshotChanged() {
        EvidenceSearchPort.Locator locator = new EvidenceSearchPort.Locator("p=3", 0, 8);
        EvidenceSearchPort.Evidence evidence = evidence(locator, "chunk-1", "PG 正文一");
        EvidenceSearchPort.Revalidation request = new EvidenceSearchPort.Revalidation(
                EvidenceSearchPort.Scope.all(), List.of(evidence));
        when(generations.active()).thenReturn(Optional.of(new IndexGeneration("gen-2", "embed-model", 3,
                "idx-2", "ACTIVE")));
        assertThat(service.validateLockedEvidenceInTx(request).state())
                .isEqualTo(EvidenceSearchPort.ValidationState.INVALID);

        when(generations.active()).thenReturn(Optional.of(new IndexGeneration(GENERATION, "embed-model", 3,
                "idx", "ACTIVE")));
        when(snapshots.findMaterialSnapshot(MATERIAL, VERSION, 2L, GENERATION, "chunk-1"))
                .thenReturn(Optional.of(new EvidenceSnapshotStore.Row(MATERIAL, VERSION, UUID.randomUUID(),
                        3L, "chunk-1", "快照标题", "PG 正文一", locator, List.of())));
        assertThat(service.validateLockedEvidenceInTx(request).state())
                .isEqualTo(EvidenceSearchPort.ValidationState.INVALID);
    }

    @Test
    void unknownOutboundEvidenceDependenciesFailClosedAsUnavailable() {
        EvidenceSearchPort.Evidence evidence = evidence(
                new EvidenceSearchPort.Locator("p=3", 0, 8), "chunk-1", "PG 正文一");
        EvidenceSearchPort.Revalidation request = new EvidenceSearchPort.Revalidation(
                EvidenceSearchPort.Scope.all(), List.of(evidence));
        when(activations.lockForEvidence(any())).thenThrow(new IllegalStateException("material db down"));
        assertThat(service.lockEvidenceInTx(request).state())
                .isEqualTo(EvidenceSearchPort.ValidationState.UNAVAILABLE);

        when(snapshots.findMaterialSnapshot(MATERIAL, VERSION, 2L, GENERATION, "chunk-1"))
                .thenThrow(new IllegalStateException("snapshot db down"));
        assertThat(service.validateLockedEvidenceInTx(request).state())
                .isEqualTo(EvidenceSearchPort.ValidationState.UNAVAILABLE);
    }

    @Test
    void rejectsEvidenceWhenFileOrSentMediaRelationChanged() {
        UUID replacementFile = UUID.randomUUID();
        when(activations.lockForEvidence(any())).thenReturn(Optional.of(List.of(
                new MaterialPorts.ActivationEvidence(
                        new MaterialPorts.ActivationTarget(MATERIAL, null, null), activeMaterial,
                        replacementFile))));
        EvidenceSearchPort.Evidence evidence = evidence(
                new EvidenceSearchPort.Locator("p=3", 0, 8), "chunk-1", "PG 正文一");
        assertThat(service.lockEvidenceInTx(new EvidenceSearchPort.Revalidation(
                EvidenceSearchPort.Scope.all(), List.of(evidence))).state())
                .isEqualTo(EvidenceSearchPort.ValidationState.INVALID);

        when(activations.lockForEvidence(any())).thenReturn(Optional.of(List.of(
                new MaterialPorts.ActivationEvidence(
                        new MaterialPorts.ActivationTarget(MATERIAL, null, null), activeMaterial, FILE))));
        UUID imageId = UUID.randomUUID();
        EvidenceSearchPort.Locator locator = new EvidenceSearchPort.Locator("p=3", 0, 8);
        EvidenceSearchPort.Evidence withMedia = new EvidenceSearchPort.Evidence(
                SCOPE + ":chunk-1", MATERIAL, VERSION, FILE, "chunk-1", SCOPE, GENERATION, 2L, 3L,
                locator, "PG 正文一", List.of(new EvidenceSearchPort.MediaRef(MATERIAL, VERSION, FILE,
                        imageId, "image/png", locator)), 1, "快照标题");
        when(snapshots.findMaterialSnapshot(MATERIAL, VERSION, 2L, GENERATION, "chunk-1"))
                .thenReturn(Optional.of(new EvidenceSnapshotStore.Row(MATERIAL, VERSION, FILE, 3L,
                        "chunk-1", "快照标题", "PG 正文一", locator, List.of())));
        assertThat(service.validateLockedEvidenceInTx(new EvidenceSearchPort.Revalidation(
                EvidenceSearchPort.Scope.all(), List.of(withMedia))).state())
                .isEqualTo(EvidenceSearchPort.ValidationState.INVALID);
    }

    @Test
    void candidateReferenceCapturesStableIdentityAndDefaultRestoreFailsClosed() {
        EvidenceSearchPort.Locator locator = new EvidenceSearchPort.Locator("p=3", 0, 8);
        EvidenceSearchPort.Evidence evidence = evidence(locator, "chunk-1", "PG 正文一");
        EvidenceSearchPort.CandidateRef ref = EvidenceSearchPort.CandidateRef.from(evidence);

        assertThat(ref.evidenceId()).isEqualTo(evidence.evidenceId());
        assertThat(ref.materialId()).isEqualTo(evidence.materialId());
        assertThat(ref.materialVersionId()).isEqualTo(evidence.materialVersionId());
        assertThat(ref.materialFileId()).isEqualTo(evidence.materialFileId());
        assertThat(ref.chunkKey()).isEqualTo(evidence.chunkKey());
        assertThat(ref.scopeKey()).isEqualTo(evidence.scopeKey());
        assertThat(ref.modelGeneration()).isEqualTo(evidence.modelGeneration());
        assertThat(ref.publicationEpoch()).isEqualTo(evidence.publicationEpoch());
        assertThat(ref.sourceRevision()).isEqualTo(evidence.sourceRevision());
        assertThat(ref.rank()).isEqualTo(evidence.rank());

        EvidenceSearchPort defaults = new EvidenceSearchPort() {
            @Override
            public ChannelResults searchByChannel(Query query) {
                return new ChannelResults(List.of(
                        new RankedChannel(Channel.BM25, List.of()),
                        new RankedChannel(Channel.KNN, List.of())));
            }
        };
        assertThat(defaults.restore(List.of())).isEmpty();
        assertThatThrownBy(() -> defaults.restore(List.of(ref)))
                .isInstanceOf(EvidenceSearchPort.Unavailable.class);
        assertThatThrownBy(() -> defaults.restore(null))
                .isInstanceOf(EvidenceSearchPort.Unavailable.class);
    }

    @Test
    void restoresEvidenceInRequestedOrderFromPgSnapshotWithoutSearchRecall() {
        EvidenceSearchPort.Locator locator = new EvidenceSearchPort.Locator("p=3", 0, 8);
        UUID mediaId = UUID.randomUUID();
        EvidenceSearchPort.MediaRef media = new EvidenceSearchPort.MediaRef(MATERIAL, VERSION, FILE,
                mediaId, "image/png", locator);
        EvidenceSearchPort.Evidence firstEvidence = new EvidenceSearchPort.Evidence(
                SCOPE + ":chunk-1", MATERIAL, VERSION, FILE, "chunk-1", SCOPE, GENERATION, 2L, 3L,
                locator, "旧正文一", List.of(media), 1, "旧标题一");
        EvidenceSearchPort.Evidence secondEvidence = new EvidenceSearchPort.Evidence(
                SCOPE + ":chunk-2", MATERIAL, VERSION, FILE, "chunk-2", SCOPE, GENERATION, 2L, 3L,
                locator, "旧正文二", List.of(), 2, "旧标题二");
        EvidenceSearchPort.CandidateRef firstRef = EvidenceSearchPort.CandidateRef.from(firstEvidence);
        EvidenceSearchPort.CandidateRef secondRef = EvidenceSearchPort.CandidateRef.from(secondEvidence);
        EvidenceSnapshotStore.Row secondRow = new EvidenceSnapshotStore.Row(MATERIAL, VERSION, FILE,
                3L, "chunk-2", "快照标题二", "PG 正文二", locator, List.of());
        EvidenceSnapshotStore.Row firstRow = new EvidenceSnapshotStore.Row(MATERIAL, VERSION, FILE,
                3L, "chunk-1", "快照标题一", "PG 正文一", locator, List.of(media));
        when(snapshots.findMaterialSnapshot(MATERIAL, VERSION, 2L, GENERATION, "chunk-1"))
                .thenReturn(Optional.of(firstRow));
        when(snapshots.findMaterialSnapshot(MATERIAL, VERSION, 2L, GENERATION, "chunk-2"))
                .thenReturn(Optional.of(secondRow));

        List<EvidenceSearchPort.Evidence> restored = service.restore(List.of(secondRef, firstRef));

        assertThat(restored).extracting(EvidenceSearchPort.Evidence::chunkKey)
                .containsExactly("chunk-2", "chunk-1");
        assertThat(restored).extracting(EvidenceSearchPort.Evidence::text)
                .containsExactly("PG 正文二", "PG 正文一");
        assertThat(restored).extracting(EvidenceSearchPort.Evidence::title)
                .containsExactly("快照标题二", "快照标题一");
        assertThat(restored).extracting(EvidenceSearchPort.Evidence::rank).containsExactly(2, 1);
        assertThat(restored.get(1).mediaRefs()).containsExactly(media);
        assertThat(restored.get(1).locator()).isEqualTo(locator);
        assertThat(restored.get(1).evidenceId()).isEqualTo(firstRef.evidenceId());
        assertThat(restored.get(1).scopeKey()).isEqualTo(SCOPE);
        assertThat(restored.get(1).modelGeneration()).isEqualTo(GENERATION);
        assertThat(restored.get(1).publicationEpoch()).isEqualTo(2L);
        assertThat(restored.get(1).sourceRevision()).isEqualTo(3L);

        InOrder order = inOrder(snapshots);
        order.verify(snapshots).findMaterialSnapshot(MATERIAL, VERSION, 2L, GENERATION, "chunk-2");
        order.verify(snapshots).findMaterialSnapshot(MATERIAL, VERSION, 2L, GENERATION, "chunk-1");
        verifyNoInteractions(projection, courses, materials);
    }

    @Test
    void emptyRestoreReturnsEmptyWithoutSnapshotOrSearch() {
        assertThat(service.restore(List.of())).isEmpty();
        verifyNoInteractions(snapshots, projection);
    }

    @Test
    void restoreFailsClosedWhenSnapshotIsMissingOrUnavailable() {
        EvidenceSearchPort.CandidateRef ref = EvidenceSearchPort.CandidateRef.from(
                evidence(new EvidenceSearchPort.Locator("p=3", 0, 8), "chunk-1", "PG 正文一"));
        when(snapshots.findMaterialSnapshot(MATERIAL, VERSION, 2L, GENERATION, "chunk-1"))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.restore(List.of(ref)))
                .isInstanceOf(EvidenceSearchPort.Unavailable.class)
                .hasMessageContaining("snapshot");

        when(snapshots.findMaterialSnapshot(MATERIAL, VERSION, 2L, GENERATION, "chunk-1"))
                .thenReturn(null);
        assertThatThrownBy(() -> service.restore(List.of(ref)))
                .isInstanceOf(EvidenceSearchPort.Unavailable.class);

        when(snapshots.findMaterialSnapshot(MATERIAL, VERSION, 2L, GENERATION, "chunk-1"))
                .thenThrow(new IllegalStateException("snapshot db down"));
        assertThatThrownBy(() -> service.restore(List.of(ref)))
                .isInstanceOf(EvidenceSearchPort.Unavailable.class);
    }

    @Test
    void restoreRejectsSnapshotIdentityRevisionAndMediaMismatches() {
        EvidenceSearchPort.Locator locator = new EvidenceSearchPort.Locator("p=3", 0, 8);
        EvidenceSearchPort.CandidateRef ref = EvidenceSearchPort.CandidateRef.from(
                evidence(locator, "chunk-1", "正文"));
        List<EvidenceSnapshotStore.Row> invalidRows = List.of(
                new EvidenceSnapshotStore.Row(UUID.randomUUID(), VERSION, FILE, 3L, "chunk-1",
                        "t", "正文", locator, List.of()),
                new EvidenceSnapshotStore.Row(MATERIAL, UUID.randomUUID(), FILE, 3L, "chunk-1",
                        "t", "正文", locator, List.of()),
                new EvidenceSnapshotStore.Row(MATERIAL, VERSION, UUID.randomUUID(), 3L, "chunk-1",
                        "t", "正文", locator, List.of()),
                new EvidenceSnapshotStore.Row(MATERIAL, VERSION, FILE, 4L, "chunk-1",
                        "t", "正文", locator, List.of()),
                new EvidenceSnapshotStore.Row(MATERIAL, VERSION, FILE, 3L, "chunk-2",
                        "t", "正文", locator, List.of()),
                new EvidenceSnapshotStore.Row(MATERIAL, VERSION, FILE, 3L, "chunk-1",
                        "t", "正文", locator, List.of(new EvidenceSearchPort.MediaRef(
                                MATERIAL, VERSION, UUID.randomUUID(), UUID.randomUUID(),
                                "image/png", locator))));
        for (EvidenceSnapshotStore.Row row : invalidRows) {
            when(snapshots.findMaterialSnapshot(MATERIAL, VERSION, 2L, GENERATION, "chunk-1"))
                    .thenReturn(Optional.of(row));
            assertThatThrownBy(() -> service.restore(List.of(ref)))
                    .isInstanceOf(EvidenceSearchPort.Unavailable.class)
                    .hasMessageContaining("snapshot");
        }
    }

    @Test
    void restoreRejectsRetiredGenerationAndNullCandidate() {
        EvidenceSearchPort.CandidateRef ref = EvidenceSearchPort.CandidateRef.from(
                evidence(new EvidenceSearchPort.Locator("p=3", 0, 8), "chunk-1", "正文"));
        when(generations.active()).thenReturn(Optional.of(new IndexGeneration("gen-2", "embed-model", 3,
                "idx-2", "ACTIVE")));
        assertThatThrownBy(() -> service.restore(List.of(ref)))
                .isInstanceOf(EvidenceSearchPort.Unavailable.class);
        verifyNoInteractions(snapshots, projection);

        when(generations.active()).thenReturn(Optional.of(new IndexGeneration(GENERATION, "embed-model", 3,
                "idx", "ACTIVE")));
        assertThatThrownBy(() -> service.restore(java.util.Arrays.asList((EvidenceSearchPort.CandidateRef) null)))
                .isInstanceOf(EvidenceSearchPort.Unavailable.class);
    }

    private static EvidenceSearchPort.Evidence evidence(EvidenceSearchPort.Locator locator,
            String chunkKey, String text) {
        return new EvidenceSearchPort.Evidence(SCOPE + ":" + chunkKey, MATERIAL, VERSION, FILE,
                chunkKey, SCOPE, GENERATION, 2L, 3L, locator, text, List.of(), 1, "快照标题");
    }

    private static SearchProjection.Hit hit(String documentId, String chunkId, String body, double score) {
        return new SearchProjection.Hit(documentId, chunkId, "MATERIAL", null, null, null,
                MATERIAL.toString(), VERSION.toString(), "投影标题", body, "", "MATERIAL", "file:locator", score);
    }
}
