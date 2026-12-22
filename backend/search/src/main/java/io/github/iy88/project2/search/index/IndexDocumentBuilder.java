package io.github.iy88.project2.search.index;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.search.domain.SearchChunk;
import io.github.iy88.project2.search.domain.SearchChunker;
import io.github.iy88.project2.search.domain.SourceText;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public final class IndexDocumentBuilder {
    /**
     * Version of the text cleaning and chunking rules. Raise it when they change: scopes projected by other
     * rules are then rebuilt from their frozen input instead of being served or copied into a new generation.
     */
    static final String RULES_VERSION = "text2";

    private final SearchChunker chunker = new SearchChunker();

    public List<IndexDocument> course(IndexAttempt attempt, CoursePorts.FrozenCourse frozen) {
        if (!frozen.identity().courseId().equals(attempt.subjectId())
                || !frozen.identity().contentId().equals(attempt.candidateId())
                || frozen.identity().publicationEpoch() != attempt.publicationEpoch()
                || !frozen.inputDigest().equals(attempt.inputDigest())) {
            throw new InputChanged();
        }
        List<IndexDocument> documents = new ArrayList<>();
        String name = frozen.name() == null ? "" : frozen.name();
        String intro = frozen.intro() == null ? "" : frozen.intro();
        String metadata = name + "\n" + intro;
        documents.add(new IndexDocument("metadata", "COURSE_METADATA", frozen.identity().courseId(),
                frozen.identity().contentId(), null, null, null, null, name, intro, "",
                "COURSE", "metadata", metadata, Map.of("source", "COURSE", "chunkKey", "metadata")));
        for (CoursePorts.IndexSection section : frozen.sections()) {
            String outlineKey = "outline:" + section.sectionId();
            String outlineText = section.sectionTitle() + "\n" + section.chapterTitle();
            documents.add(new IndexDocument(outlineKey, "COURSE_OUTLINE", frozen.identity().courseId(),
                    frozen.identity().contentId(), section.sectionId(), null, null, null,
                    section.sectionTitle(), section.chapterTitle(), section.chapterTitle(), "OUTLINE",
                    "section:" + section.sectionId(), outlineText,
                    Map.of("source", "OUTLINE", "chapterId", section.chapterId().toString(),
                            "sectionId", section.sectionId().toString())));
            List<SearchChunk> chunks = chunker.chunks("body:" + section.sectionId(), section.sectionTitle(),
                    SourceText.MARKDOWN, section.bodyMarkdown(), SearchChunker.DEFAULT_MAX_CODE_POINTS);
            for (SearchChunk chunk : chunks) {
                documents.add(new IndexDocument(chunk.chunkKey(), "SECTION_BODY", frozen.identity().courseId(),
                        frozen.identity().contentId(), section.sectionId(), null, null, null,
                        section.sectionTitle(), chunk.text(), section.chapterTitle(), "SECTION",
                        "section:" + section.sectionId() + ":" + chunk.start() + ":" + chunk.end(), chunk.text(),
                        Map.of("source", "SECTION", "chapterId", section.chapterId().toString(),
                                "sectionId", section.sectionId().toString(), "start", chunk.start(),
                                "end", chunk.end())));
            }
        }
        return List.copyOf(documents);
    }

    public List<IndexDocument> material(IndexAttempt attempt, MaterialPorts.FrozenMaterial frozen) {
        MaterialPorts.ActiveMaterial source = frozen.source();
        // The intent names the exact source revision and file set it was accepted for.
        if (!source.materialId().equals(attempt.subjectId())
                || !source.materialVersionId().equals(attempt.candidateId())
                || source.publicationEpoch() != attempt.publicationEpoch()
                || !frozen.contentHash().equals(attempt.inputDigest())
                || !Long.valueOf(source.sourceRevision()).equals(attempt.sourceRevision())
                || !Objects.equals(source.fileSetFingerprint(), attempt.fileSetFingerprint())) {
            throw new InputChanged();
        }
        var spreadsheet = new SpreadsheetCellContext(frozen.blocks());
        List<IndexDocument> documents = new ArrayList<>();
        for (MaterialPorts.Block block : frozen.blocks()) {
            String stable = "material:" + source.materialId() + ":" + block.blockId();
            String title = block.unitRef() == null || block.unitRef().isBlank()
                    ? source.name() : block.unitRef() + " " + source.name();
            // Extracted material text is plain text; nothing in it is Markdown syntax.
            List<SearchChunk> chunks = chunker.chunks(stable, title, spreadsheet.forBlock(block), SourceText.PLAIN_TEXT,
                    block.text() == null ? "" : block.text(), SearchChunker.DEFAULT_MAX_CODE_POINTS);
            for (SearchChunk chunk : chunks) {
                documents.add(new IndexDocument(chunk.chunkKey(), "MATERIAL", null, null, null,
                        source.materialId(), source.materialVersionId(), block.fileId(), title, chunk.text(),
                        block.unitRef(), "MATERIAL",
                        "file:" + block.fileId() + ":" + block.ordinal() + ":" + chunk.start() + ":"
                                + chunk.end(), chunk.text(),
                        locator(source, block, chunk)));
            }
        }
        return List.copyOf(documents);
    }

    private static Map<String, Object> locator(MaterialPorts.ActiveMaterial source, MaterialPorts.Block block,
            SearchChunk chunk) {
        Map<String, Object> locator = new LinkedHashMap<>();
        locator.put("source", "MATERIAL");
        locator.put("materialId", source.materialId().toString());
        locator.put("materialVersionId", source.materialVersionId().toString());
        locator.put("fileId", block.fileId() == null ? "" : block.fileId().toString());
        locator.put("blockId", block.blockId() == null ? "" : block.blockId().toString());
        locator.put("unitRef", block.unitRef() == null ? "" : block.unitRef());
        locator.put("start", chunk.start());
        locator.put("end", chunk.end());
        return Map.copyOf(locator);
    }

    public static String digest(List<IndexDocument> documents) {
        List<String> lines = new ArrayList<>();
        for (IndexDocument document : documents) {
            lines.add(document.chunkKey() + ":" + document.inputHash());
        }
        lines.sort(String::compareTo);
        return IndexDocument.digest(String.join("\n", lines));
    }

    public static String scope(IndexAttempt attempt, String generation) {
        return generation + ":" + attempt.candidateId() + ":" + attempt.publicationEpoch() + ":"
                + attempt.attempt();
    }

    public static final class InputChanged extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        public InputChanged() {
            super("Frozen input no longer matches the accepted intent");
        }
    }
}
