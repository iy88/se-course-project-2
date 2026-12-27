package io.github.iy88.project2.search.evidence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.junit.jupiter.api.Test;

class JdbcEvidenceSnapshotStoreTest {
    private static final UUID MATERIAL = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID VERSION = UUID.fromString("10000000-0000-4000-8000-000000000002");
    private static final UUID FILE = UUID.fromString("10000000-0000-4000-8000-000000000003");
    private static final UUID IMAGE = UUID.fromString("10000000-0000-4000-8000-000000000004");

    @Test
    void fortyChunksUseOneBoundQueryAndOnlyIdenticalKeysAreDeduplicated() {
        var jdbc = mock(JdbcTemplate.class);
        var store = new JdbcEvidenceSnapshotStore(jdbc);
        var keys = new ArrayList<EvidenceSnapshotStore.Key>();
        for (int i = 0; i < 40; i++) {
            keys.add(new EvidenceSnapshotStore.Key(MATERIAL, VERSION, 7, "model", "chunk-" + i));
        }
        keys.add(keys.getFirst());
        keys.add(new EvidenceSnapshotStore.Key(MATERIAL, VERSION, 8, "model", "chunk-0"));
        assertThat(store.materialSnapshots(List.of())).isEmpty();
        assertThat(store.materialSnapshots(keys)).isEmpty();
        var query = ArgumentCaptor.forClass(String.class);
        var params = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(query.capture(), any(RowCallbackHandler.class), params.capture());
        assertThat(params.getValue()).hasSize(1 + 5 * 41)
                .startsWith("MATERIAL", MATERIAL, VERSION, 7L, "model", "chunk-0")
                .endsWith(MATERIAL, VERSION, 8L, "model", "chunk-0");
        assertThat(query.getValue()).contains("JOIN search_active_scope", "JOIN search_index_attempt",
                "i.attempt = a.attempt").doesNotContain("chunk-0");
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void courseSnapshotMustMatchItsSectionAndContent() {
        UUID course = UUID.randomUUID();
        UUID content = UUID.randomUUID();
        UUID section = UUID.randomUUID();
        var ref = new io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionRef(
                course, content, section, "SECTION_BODY", 1, "gen", "key", "body");
        var document = new io.github.iy88.project2.search.index.IndexDocument("body", "SECTION_BODY",
                course, content, section, null, null, null, "树", "正文", "基础", "SECTION",
                "section:" + section, "正文", java.util.Map.of());
        String json = tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(document);
        var result = JdbcEvidenceSnapshotStore.sectionPassage(ref, json, "正文");
        assertThat(result.title()).isEqualTo("基础 · 树");
        assertThatThrownBy(() -> JdbcEvidenceSnapshotStore.sectionPassage(ref,
                json.replace(content.toString(), UUID.randomUUID().toString()), "正文"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void parsesSnapshotTextLocatorAndMediaRelationsWithActiveIdentity() {
        String locator = "{\"source\":\"MATERIAL\",\"materialId\":\"" + MATERIAL
                + "\",\"materialVersionId\":\"" + VERSION + "\",\"fileId\":\"" + FILE
                + "\",\"unitRef\":\"p=3\",\"start\":4,\"end\":19,\"mediaRefs\":[{"
                + "\"mediaId\":\"" + IMAGE + "\",\"mediaType\":\"image/png\","
                + "\"unitRef\":\"p=3\",\"start\":10,\"end\":11}]}";
        String document = "{\"chunk_id\":\"chunk-1\",\"material_id\":\"" + MATERIAL
                + "\",\"material_version_id\":\"" + VERSION + "\",\"material_file_id\":\""
                + FILE + "\"}";
        EvidenceSnapshotStore.Row row = JdbcEvidenceSnapshotStore.parseRow("标题", "正文", locator,
                document, 7L, MATERIAL, VERSION, "chunk-1");
        assertThat(row.materialId()).isEqualTo(MATERIAL);
        assertThat(row.materialVersionId()).isEqualTo(VERSION);
        assertThat(row.materialFileId()).isEqualTo(FILE);
        assertThat(row.sourceRevision()).isEqualTo(7L);
        assertThat(row.text()).isEqualTo("正文");
        assertThat(row.title()).isEqualTo("标题");
        assertThat(row.locator().unitRef()).isEqualTo("p=3");
        assertThat(row.locator().start()).isEqualTo(4);
        assertThat(row.locator().end()).isEqualTo(19);
        assertThat(row.mediaRefs()).hasSize(1);
        assertThat(row.mediaRefs().getFirst().mediaId()).isEqualTo(IMAGE);
        assertThat(row.mediaRefs().getFirst().mediaType()).isEqualTo("image/png");
    }

    @Test
    void rejectsSnapshotFromAnotherMaterialVersion() {
        String locator = "{\"unitRef\":\"p=1\"}";
        String document = "{\"chunk_id\":\"chunk-1\",\"material_id\":\"" + MATERIAL
                + "\",\"material_version_id\":\"" + UUID.randomUUID() + "\"}";
        assertThatThrownBy(() -> JdbcEvidenceSnapshotStore.parseRow("t", "body", locator, document, 1L,
                MATERIAL, VERSION, "chunk-1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not match");
    }

    @Test
    void rejectsSnapshotWithAnotherChunkKey() {
        String locator = "{\"unitRef\":\"p=1\"}";
        String document = "{\"chunk_id\":\"chunk-other\",\"material_id\":\"" + MATERIAL
                + "\",\"material_version_id\":\"" + VERSION + "\"}";
        assertThatThrownBy(() -> JdbcEvidenceSnapshotStore.parseRow("t", "body", locator, document, 1L,
                MATERIAL, VERSION, "chunk-1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("chunk");
    }
}
