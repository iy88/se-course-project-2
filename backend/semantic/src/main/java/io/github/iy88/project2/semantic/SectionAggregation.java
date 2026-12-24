package io.github.iy88.project2.semantic;

import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort.CourseEntry;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.SourceChunk;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.SourceManifestRef;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.SourceManifestUnavailable;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.SourcePage;
import io.github.iy88.project2.semantic.VectorIndex.Value;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Only bounded running sums and provenance, never copies of individual search documents. */
record SectionAggregation(SourceManifestRef ref, String cursor, int seen, String lastKey,
        Map<String, Sum> sums) {
    record Sum(double[] values, String fingerprint, int count) { }
    record Result(List<VectorNode> nodes, List<Value> values) { }

    SectionAggregation(SourceManifestRef ref) {
        this(ref, null, 0, null, new LinkedHashMap<>());
    }

    SectionAggregation accept(SourcePage page) {
        int total = seen + page.chunks().size();
        if (!ref.equals(page.manifestRef()) || total > ref.expectedChunkCount()
                || page.complete() != (total == ref.expectedChunkCount())
                || !page.complete() && (page.nextCursor() == null || page.chunks().isEmpty())) {
            throw new SourceManifestUnavailable();
        }
        String previous = lastKey;
        for (SourceChunk chunk : page.chunks()) {
            if (previous != null && previous.compareTo(chunk.chunkKey()) >= 0) {
                throw new SourceManifestUnavailable();
            }
            previous = chunk.chunkKey();
            add(chunk);
        }
        return new SectionAggregation(ref, page.nextCursor(), total, previous, sums);
    }

    private void add(SourceChunk chunk) {
        if (chunk.embedding().size() != ref.dimensions() || chunk.locator() == null
                || chunk.locator().sectionId() == null) {
            return;
        }
        if (!"SECTION_BODY".equals(chunk.kind()) && !"COURSE_OUTLINE".equals(chunk.kind())) {
            return;
        }
        double[] input = VectorMath.normalized(chunk.embedding().stream().mapToDouble(Float::doubleValue).toArray());
        if (input == null) {
            return;
        }
        String key = chunk.kind() + chunk.locator().sectionId();
        Sum sum = sums.computeIfAbsent(key, ignored -> new Sum(new double[input.length], "", 0));
        for (int i = 0; i < input.length; i++) {
            sum.values()[i] += input[i];
        }
        sums.put(key, new Sum(sum.values(), VectorMath.digest(sum.fingerprint() + chunk.vectorDigest()), sum.count() + 1));
    }

    Result finish(CourseEntry course) {
        var nodes = new ArrayList<VectorNode>();
        var values = new ArrayList<Value>();
        var chapters = new LinkedHashMap<UUID, List<Value>>();
        for (var section : course.sections()) {
            Sum source = sums.getOrDefault("SECTION_BODY" + section.sectionId(),
                    sums.get("COURSE_OUTLINE" + section.sectionId()));
            Value value = sectionValue(source);
            if (value != null) {
                values.add(value);
                chapters.computeIfAbsent(section.chapterId(), ignored -> new ArrayList<>()).add(value);
            }
            nodes.add(node(section.sectionId(), section.chapterId(), value));
        }
        var means = chapters.values().stream().map(chapter -> VectorMath.mean(
                chapter.stream().map(Value::data).toList())).filter(Objects::nonNull).toList();
        double[] mean = VectorMath.mean(means);
        Value root = null;
        if (mean != null) {
            String fingerprint = chapters.values().stream().map(group -> group.stream()
                    .map(Value::digest).toList()).toList().toString();
            root = new Value(digest("COURSE", fingerprint), mean, means.size());
            values.add(root);
        }
        nodes.add(node(null, null, root));
        nodes.sort(Comparator.comparing(VectorNode::key));
        return new Result(nodes, values);
    }

    private Value sectionValue(Sum sum) {
        if (sum == null) {
            return null;
        }
        double[] norm = VectorMath.normalized(sum.values());
        return norm == null ? null : new Value(digest("SECTION", sum.fingerprint()), norm, sum.count());
    }

    private String digest(String type, String input) {
        return VectorMath.digest("v1:DOCUMENT:" + ref.modelGeneration() + ":" + ref.dimensions() + ":" + type + ":" + input);
    }

    private VectorNode node(UUID section, UUID chapter, Value value) {
        return new VectorNode(VectorNode.key(ref.courseId(), section), ref.courseId(), ref.contentId(),
                ref.publicationEpoch(), section, chapter, value == null ? null : value.digest());
    }
}
