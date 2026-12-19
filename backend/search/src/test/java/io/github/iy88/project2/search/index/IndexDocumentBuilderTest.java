package io.github.iy88.project2.search.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IndexDocumentBuilderTest {
    private final IndexDocumentBuilder builder = new IndexDocumentBuilder();
    private final UUID subject = UUID.randomUUID();
    private final UUID version = UUID.randomUUID();

    @Test
    void separatesOutlineAndBodyAndRejectsChangedCourseInput() {
        var attempt = attempt(PublicationPort.Kind.COURSE);
        var identity = new CoursePorts.ActiveCourseIdentity(subject, version, 3);
        var section = new CoursePorts.IndexSection(UUID.randomUUID(), "图论", UUID.randomUUID(), "路径", "私有正文");
        var frozen = new CoursePorts.FrozenCourse(identity, "课程", "简介", 1, "digest", null, List.of(section));
        var docs = builder.course(attempt, frozen);
        assertThat(docs).extracting(IndexDocument::documentKind)
                .containsExactly("COURSE_METADATA", "COURSE_OUTLINE", "SECTION_BODY");
        assertThat(docs.get(1).embeddingText()).contains("图论").doesNotContain("私有正文");
        assertThat(docs.get(2).embeddingText()).contains("私有正文");
        assertThat(docs.get(2).locator()).containsEntry("sectionId", section.sectionId().toString());
        assertThatThrownBy(() -> builder.course(attempt, new CoursePorts.FrozenCourse(
                identity, null, null, 1, "changed", null, List.of()))).isInstanceOf(IndexDocumentBuilder.InputChanged.class);
    }

    @Test
    void materialKeepsFilePositionsAndRejectsSupersededVersions() {
        var attempt = attempt(PublicationPort.Kind.MATERIAL);
        var source = new MaterialPorts.ActiveMaterial(subject, version, 1, 3, "set", "讲义");
        var file = UUID.randomUUID();
        var blocks = List.of(new MaterialPorts.Block(UUID.randomUUID(), file, 1, "第一章", "长".repeat(1500) + "尾词"),
                new MaterialPorts.Block(UUID.randomUUID(), null, 2, null, "附录"),
                new MaterialPorts.Block(UUID.randomUUID(), file, 3, "", null));
        var frozen = new MaterialPorts.FrozenMaterial(source, 1, "digest", blocks);
        var docs = builder.material(attempt, frozen);
        assertThat(docs).hasSize(3).isEqualTo(builder.material(attempt, frozen));
        assertThat(docs.get(0).title()).isEqualTo("第一章 讲义");
        assertThat(docs.get(1).body()).contains("尾词");
        assertThat(docs.get(1).locator()).containsEntry("fileId", file.toString());
        assertThat(docs.getLast().locator()).containsEntry("unitRef", "").containsEntry("fileId", "");
        assertThat(docs.getLast().title()).isEqualTo("讲义");
        for (var stale : List.of(new MaterialPorts.ActiveMaterial(UUID.randomUUID(), version, 1, 3, "set", "讲义"),
                new MaterialPorts.ActiveMaterial(subject, UUID.randomUUID(), 1, 3, "set", "讲义"),
                new MaterialPorts.ActiveMaterial(subject, version, 1, 4, "set", "讲义"),
                new MaterialPorts.ActiveMaterial(subject, version, 2, 3, "set", "讲义"),
                new MaterialPorts.ActiveMaterial(subject, version, 1, 3, "other", "讲义"))) {
            assertThatThrownBy(() -> builder.material(attempt, new MaterialPorts.FrozenMaterial(stale, 1, "digest", blocks)))
                    .isInstanceOf(IndexDocumentBuilder.InputChanged.class);
        }
    }

    @Test
    void materialRejectsAnIntentWithoutItsSourceIdentity() {
        var source = new MaterialPorts.ActiveMaterial(subject, version, 1, 3, "set", "讲义");
        var frozen = new MaterialPorts.FrozenMaterial(source, 1, "digest", List.of());
        for (IndexAttempt incomplete : List.of(
                new IndexAttempt(PublicationPort.Kind.MATERIAL, subject, version, 3, 1, "digest", null, null,
                        "set", "RUNNING", null, null, null, null, null, null, null, null, null),
                new IndexAttempt(PublicationPort.Kind.MATERIAL, subject, version, 3, 1, "digest", null, 1L, null,
                        "RUNNING", null, null, null, null, null, null, null, null, null))) {
            assertThatThrownBy(() -> builder.material(incomplete, frozen))
                    .isInstanceOf(IndexDocumentBuilder.InputChanged.class);
        }
    }

    @Test
    void parsesCourseMarkdownAndKeepsMaterialTextAsWritten() {
        var section = new CoursePorts.IndexSection(UUID.randomUUID(), "梯度", UUID.randomUUID(), "Fourier",
                "[笔记](https://example.com) f(x) = (x+1)");
        var course = builder.course(attempt(PublicationPort.Kind.COURSE), new CoursePorts.FrozenCourse(
                new CoursePorts.ActiveCourseIdentity(subject, version, 3), "课程", "简介", 1, "digest", null,
                List.of(section)));
        assertThat(course.getLast().embeddingText().replaceAll("\\s+", " ")).isEqualTo("Fourier 笔记 f(x) = (x+1)");
        var source = new MaterialPorts.ActiveMaterial(subject, version, 1, 3, "set", "讲义");
        var material = builder.material(attempt(PublicationPort.Kind.MATERIAL), new MaterialPorts.FrozenMaterial(
                source, 1, "digest", List.of(new MaterialPorts.Block(UUID.randomUUID(), UUID.randomUUID(), 1, "第一章",
                        "(x) <y> *z* #1"))));
        assertThat(material.getFirst().body()).isEqualTo("第一章 讲义\n(x) <y> *z* #1");
    }

    private IndexAttempt attempt(PublicationPort.Kind kind) {
        return new IndexAttempt(kind, subject, version, 3, 1, "digest", null, 1L, "set", "RUNNING",
                null, null, null, null, null, null, null, null, null);
    }
}
