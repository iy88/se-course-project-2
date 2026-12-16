package io.github.iy88.project2.acceptance;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

// TODO(#78, #79): Replace these acceptance-only tables with provider-owned fixture factories once
// both upstream slices can create their own frozen publication candidates for integration tests.
/** Test-only fixture tables. Nothing here is an upstream 01 or 02 production table. */
public class AcceptanceFixtureStore {
    static final String NAMESPACE = "i0203-search-acceptance";
    private final JdbcTemplate jdbc;

    public AcceptanceFixtureStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public void seed(Path directory) throws IOException {
        jdbc.update("DELETE FROM i0203_acceptance_binding WHERE namespace = ?", NAMESPACE);
        jdbc.update("DELETE FROM i0203_acceptance_material_block WHERE namespace = ?", NAMESPACE);
        jdbc.update("DELETE FROM i0203_acceptance_material WHERE namespace = ?", NAMESPACE);
        jdbc.update("DELETE FROM i0203_acceptance_section WHERE namespace = ?", NAMESPACE);
        jdbc.update("DELETE FROM i0203_acceptance_tag WHERE namespace = ?", NAMESPACE);
        jdbc.update("DELETE FROM i0203_acceptance_course WHERE namespace = ?", NAMESPACE);

        String sensor = text(directory, "sensor.txt")
                + "\n\n现场复核记录：静置回弹偏置只在本节正文出现，公开摘要和标题不包含该词。";
        String queue = text(directory, "queue.txt")
                + "\n\n闭馆前还书缓冲只在本节正文出现，避免与公开摘要混淆。";
        String cold = text(directory, "coldchain.txt")
                + "\n\n绝热层回温曲线只在本节正文出现，用于验证正文召回。";
        String longText = text(directory, "long.txt");
        String shared = text(directory, "shared-material.txt");
        String old = text(directory, "old-material.txt");

        UUID categoryEngineering = id("category-engineering");
        UUID categoryManagement = id("category-management");
        UUID categoryLogistics = id("category-logistics");
        UUID tagSensor = id("tag-sensor");
        UUID tagQueue = id("tag-queue");
        UUID tagCold = id("tag-cold");
        UUID tagDraft = id("tag-draft");

        CourseRow a = new CourseRow(id("course-sensor"), id("content-sensor"), "工业传感器漂移与补偿",
                "面向工业现场的压阻式传感器零点漂移识别与补偿。", categoryEngineering, "工业工程",
                Instant.parse("2026-12-01T00:00:00Z"), 1, true);
        CourseRow b = new CourseRow(id("course-queue"), id("content-queue"), "图书馆借阅排队与调度",
                "围绕借阅窗口和排队次序设计可执行的服务调度。", categoryManagement, "管理学",
                Instant.parse("2026-12-02T00:00:00Z"), 1, true);
        CourseRow c = new CourseRow(id("course-cold"), id("content-cold"), "实验室低温运输",
                "低温运输箱、蓄冷与温度监测的工程实践。", categoryLogistics, "物流",
                Instant.parse("2026-12-03T00:00:00Z"), 1, true);
        CourseRow calibration = new CourseRow(id("course-calibration"), id("content-calibration"),
                "工业计量基础", "面向工业现场的计量校准与不确定度入门。", categoryEngineering, "工业工程",
                Instant.parse("2026-12-02T00:00:00Z"), 1, true);
        CourseRow draft = new CourseRow(id("course-draft"), id("content-draft"), "未发布课程：冷链传感器内部试验",
                "仅用于验证未发布内容不会进入公开发现或匿名检索。", categoryLogistics, "物流",
                Instant.parse("2026-12-04T00:00:00Z"), 1, false);
        for (CourseRow course : List.of(a, b, c, calibration, draft)) {
            jdbc.update("""
                    INSERT INTO i0203_acceptance_course
                    (namespace, course_id, content_id, name, intro, category_id, category_name,
                     first_published_at, publication_epoch, published)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, NAMESPACE, course.courseId(), course.contentId(), course.name(), course.intro(),
                    course.categoryId(), course.categoryName(), java.sql.Timestamp.from(course.firstPublishedAt()),
                    course.publicationEpoch(), course.published());
        }
        tag(a.courseId(), tagSensor, "传感器");
        tag(b.courseId(), tagQueue, "排队");
        tag(c.courseId(), tagCold, "冷链");
        tag(calibration.courseId(), tagSensor, "传感器");
        tag(draft.courseId(), tagDraft, "内部");

        UUID chapterA = id("chapter-a");
        UUID sectionA1 = id("section-a1");
        UUID sectionA2 = id("section-a2");
        insertSection(a.contentId(), sectionA1, chapterA, "传感器零点漂移", "工业现场零点漂移", sensor, 1);
        insertSection(a.contentId(), sectionA2, chapterA, "长文附录", "长文温度补偿附录", longText, 2);
        UUID chapterB = id("chapter-b");
        UUID sectionB1 = id("section-b1");
        insertSection(b.contentId(), sectionB1, chapterB, "借阅队列", "开学季借阅排队", queue, 1);
        UUID chapterC = id("chapter-c");
        UUID sectionC1 = id("section-c1");
        insertSection(c.contentId(), sectionC1, chapterC, "低温运输箱", "运输箱温度记录", cold, 1);
        UUID chapterE = id("chapter-e");
        UUID sectionE = id("section-e");
        insertSection(calibration.contentId(), sectionE, chapterE, "计量入门", "校准与不确定度",
                "工业计量基础只使用合成测试内容。校准前确认量具状态，记录环境温度和重复测量结果，"
                        + "再用不确定度预算说明读数变化的来源。本节没有课程专属检索词。", 1);
        UUID chapterD = id("chapter-d");
        UUID sectionD1 = id("section-d1");
        insertSection(draft.contentId(), sectionD1, chapterD, "未发布试验", "未发布试验",
                "盐雾试验旁路只属于未发布课程。", 1);

        UUID materialA = id("material-a");
        UUID versionA2 = id("version-a2");
        UUID versionA1 = id("version-a1");
        UUID materialShared = id("material-shared");
        UUID versionShared = id("version-shared");
        insertMaterial(materialA, versionA2, 2, 2, "工业传感器课程讲义", true);
        insertMaterial(materialA, versionA1, 1, 1, old, false);
        insertMaterial(materialShared, versionShared, 1, 1, "跨课程共享检查表", true);
        insertBlock(versionA2, id("file-a2"), 1, "传感器讲义", sensor);
        insertBlock(versionA1, id("file-a1"), 1, "旧版讲义", old);
        insertBlock(versionShared, id("file-shared"), 1, "共享讲义", shared);
        refreshFingerprint(versionA2);
        refreshFingerprint(versionA1);
        refreshFingerprint(versionShared);
        binding(id("binding-a-material"), a.courseId(), a.contentId(), sectionA1, materialA);
        binding(id("binding-a-shared"), a.courseId(), a.contentId(), sectionA1, materialShared);
        binding(id("binding-b-shared"), b.courseId(), b.contentId(), sectionB1, materialShared);
        binding(id("binding-d-shared"), draft.courseId(), draft.contentId(), sectionD1, materialShared);
    }

    public List<UUID> courseIds() {
        return jdbc.query("SELECT course_id FROM i0203_acceptance_course WHERE namespace = ? ORDER BY course_id",
                (row, index) -> row.getObject("course_id", UUID.class), NAMESPACE);
    }

    public List<UUID> materialIds() {
        return jdbc.query("SELECT DISTINCT material_id FROM i0203_acceptance_material WHERE namespace = ? "
                + "ORDER BY material_id", (row, index) -> row.getObject("material_id", UUID.class), NAMESPACE);
    }

    public List<CourseRow> allCourses() {
        return jdbc.query("""
                SELECT course_id, content_id, name, intro, category_id, category_name, first_published_at,
                       publication_epoch, published
                FROM i0203_acceptance_course WHERE namespace = ? ORDER BY first_published_at
                """, (row, index) -> new CourseRow(row.getObject("course_id", UUID.class),
                row.getObject("content_id", UUID.class), row.getString("name"), row.getString("intro"),
                row.getObject("category_id", UUID.class), row.getString("category_name"),
                row.getTimestamp("first_published_at").toInstant(), row.getLong("publication_epoch"),
                row.getBoolean("published")), NAMESPACE);
    }

    public List<CourseRow> courses(boolean published) {
        return jdbc.query("""
                SELECT course_id, content_id, name, intro, category_id, category_name, first_published_at,
                       publication_epoch, published
                FROM i0203_acceptance_course WHERE namespace = ? AND published = ? ORDER BY course_id
                """, (row, index) -> new CourseRow(row.getObject("course_id", UUID.class),
                row.getObject("content_id", UUID.class), row.getString("name"), row.getString("intro"),
                row.getObject("category_id", UUID.class), row.getString("category_name"),
                row.getTimestamp("first_published_at").toInstant(), row.getLong("publication_epoch"),
                row.getBoolean("published")), NAMESPACE, published);
    }

    public CourseRow course(UUID courseId) {
        return jdbc.query("""
                SELECT course_id, content_id, name, intro, category_id, category_name, first_published_at,
                       publication_epoch, published
                FROM i0203_acceptance_course WHERE namespace = ? AND course_id = ?
                """, (row, index) -> new CourseRow(row.getObject("course_id", UUID.class),
                row.getObject("content_id", UUID.class), row.getString("name"), row.getString("intro"),
                row.getObject("category_id", UUID.class), row.getString("category_name"),
                row.getTimestamp("first_published_at").toInstant(), row.getLong("publication_epoch"),
                row.getBoolean("published")), NAMESPACE, courseId).stream().findFirst().orElseThrow();
    }

    public List<TagRow> tags(UUID courseId) {
        return jdbc.query("SELECT tag_id, tag_name FROM i0203_acceptance_tag WHERE namespace = ? AND course_id = ?",
                (row, index) -> new TagRow(row.getObject("tag_id", UUID.class), row.getString("tag_name")),
                NAMESPACE, courseId);
    }

    public List<SectionRow> sections(UUID contentId) {
        return jdbc.query("""
                SELECT section_id, chapter_id, chapter_title, section_title, body_markdown, seq
                FROM i0203_acceptance_section WHERE namespace = ? AND content_id = ? ORDER BY seq
                """, (row, index) -> new SectionRow(row.getObject("section_id", UUID.class),
                row.getObject("chapter_id", UUID.class), row.getString("chapter_title"),
                row.getString("section_title"), row.getString("body_markdown"), row.getInt("seq")),
                NAMESPACE, contentId);
    }

    public List<MaterialRow> activeMaterials() {
        return jdbc.query("""
                SELECT material_id, version_id, source_revision, publication_epoch, file_set_fingerprint, name
                FROM i0203_acceptance_material WHERE namespace = ? AND active = true ORDER BY material_id
                """, (row, index) -> material(row), NAMESPACE);
    }

    public MaterialRow materialVersion(UUID versionId) {
        return jdbc.query("""
                SELECT material_id, version_id, source_revision, publication_epoch, file_set_fingerprint, name
                FROM i0203_acceptance_material WHERE namespace = ? AND version_id = ?
                """, (row, index) -> material(row), NAMESPACE, versionId).stream().findFirst().orElseThrow();
    }

    public List<BlockRow> blocks(UUID versionId) {
        return jdbc.query("""
                SELECT block_id, file_id, ordinal, unit_ref, content FROM i0203_acceptance_material_block
                WHERE namespace = ? AND version_id = ? ORDER BY ordinal
                """, (row, index) -> new BlockRow(row.getObject("block_id", UUID.class),
                row.getObject("file_id", UUID.class), row.getInt("ordinal"), row.getString("unit_ref"),
                row.getString("content")), NAMESPACE, versionId);
    }

    public List<BindingRow> bindings() {
        return jdbc.query("""
                SELECT binding_id, course_id, content_id, section_id, material_id
                FROM i0203_acceptance_binding WHERE namespace = ? ORDER BY binding_id
                """, (row, index) -> new BindingRow(row.getObject("binding_id", UUID.class),
                row.getObject("course_id", UUID.class), row.getObject("content_id", UUID.class),
                row.getObject("section_id", UUID.class), row.getObject("material_id", UUID.class)), NAMESPACE);
    }

    public String courseDigest(CourseRow course) {
        StringBuilder value = new StringBuilder("course|").append(course.contentId()).append('|');
        for (SectionRow section : sections(course.contentId())) {
            value.append(section.sectionId()).append('|').append(section.sectionTitle()).append('|')
                    .append(section.body()).append('|');
        }
        return digest(value.toString());
    }

    public String materialHash(UUID versionId) {
        StringBuilder value = new StringBuilder("material|").append(versionId).append('|');
        for (BlockRow block : blocks(versionId)) {
            value.append(block.blockId()).append('|').append(block.fileId()).append('|')
                    .append(block.text()).append('|');
        }
        return digest(value.toString());
    }

    public String fileSetFingerprint(UUID versionId) {
        return materialHash(versionId);
    }

    private void tag(UUID courseId, UUID tagId, String name) {
        jdbc.update("INSERT INTO i0203_acceptance_tag (namespace, course_id, tag_id, tag_name) VALUES (?, ?, ?, ?)",
                NAMESPACE, courseId, tagId, name);
    }

    private void insertSection(UUID contentId, UUID sectionId, UUID chapterId, String chapterTitle,
            String sectionTitle, String body, int seq) {
        jdbc.update("""
                INSERT INTO i0203_acceptance_section
                (namespace, content_id, section_id, chapter_id, chapter_title, section_title, body_markdown, seq)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, NAMESPACE, contentId, sectionId, chapterId, chapterTitle, sectionTitle, body, seq);
    }

    private void insertMaterial(UUID materialId, UUID versionId, long sourceRevision, long publicationEpoch,
            String name, boolean active) {
        jdbc.update("""
                INSERT INTO i0203_acceptance_material
                (namespace, material_id, version_id, source_revision, publication_epoch, file_set_fingerprint,
                 name, active)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, NAMESPACE, materialId, versionId, sourceRevision, publicationEpoch, "",
                name, active);
    }

    private void refreshFingerprint(UUID versionId) {
        jdbc.update("UPDATE i0203_acceptance_material SET file_set_fingerprint = ? "
                + "WHERE namespace = ? AND version_id = ?", materialHash(versionId), NAMESPACE, versionId);
    }

    private void insertBlock(UUID versionId, UUID fileId, int ordinal, String unitRef, String text) {
        jdbc.update("""
                INSERT INTO i0203_acceptance_material_block
                (namespace, version_id, block_id, file_id, ordinal, unit_ref, content)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, NAMESPACE, versionId, id("block-" + versionId + "-" + ordinal), fileId, ordinal, unitRef, text);
    }

    private void binding(UUID bindingId, UUID courseId, UUID contentId, UUID sectionId, UUID materialId) {
        jdbc.update("""
                INSERT INTO i0203_acceptance_binding
                (namespace, binding_id, course_id, content_id, section_id, material_id)
                VALUES (?, ?, ?, ?, ?, ?)
                """, NAMESPACE, bindingId, courseId, contentId, sectionId, materialId);
    }

    private MaterialRow material(java.sql.ResultSet row) throws java.sql.SQLException {
        return new MaterialRow(row.getObject("material_id", UUID.class), row.getObject("version_id", UUID.class),
                row.getLong("source_revision"), row.getLong("publication_epoch"),
                row.getString("file_set_fingerprint"), row.getString("name"));
    }

    private static String text(Path directory, String name) throws IOException {
        return Files.readString(directory.resolve("extracted").resolve(name), StandardCharsets.UTF_8).strip();
    }

    static UUID id(String value) {
        return UUID.nameUUIDFromBytes(("i0203-search-acceptance:" + value).getBytes(StandardCharsets.UTF_8));
    }

    static String digest(String value) {
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    public record CourseRow(UUID courseId, UUID contentId, String name, String intro, UUID categoryId,
            String categoryName, Instant firstPublishedAt, long publicationEpoch, boolean published) { }

    public record TagRow(UUID tagId, String tagName) { }

    public record SectionRow(UUID sectionId, UUID chapterId, String chapterTitle, String sectionTitle,
            String body, int seq) { }

    public record MaterialRow(UUID materialId, UUID versionId, long sourceRevision, long publicationEpoch,
            String fileSetFingerprint, String name) { }

    public record BlockRow(UUID blockId, UUID fileId, int ordinal, String unitRef, String text) { }

    public record BindingRow(UUID bindingId, UUID courseId, UUID contentId, UUID sectionId, UUID materialId) { }
}
