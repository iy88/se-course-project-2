package io.github.iy88.project2.qa.prompt;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionPassage;
import io.github.iy88.project2.qa.rag.AttachmentContext;
import io.github.iy88.project2.qa.rag.OriginContext;
import io.github.iy88.project2.qa.rag.RagContext;
import io.github.iy88.project2.qa.rag.RagPipeline;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** Only rendered, escaped XML fragments can enter the plain message envelope. */
public final class ContextPrompts {
    public static final int VERSION = 2;

    private ContextPrompts() { }

    public static String origin(OriginContext origin) {
        var practice = origin.practice();
        String xml = PromptTemplate.ORIGIN.render(Map.of(
                "version", origin.version(), "kind", origin.type().name().toLowerCase(Locale.ROOT),
                "courseTitle", field(origin.courseTitle()), "sectionTitle", field(origin.sectionTitle()),
                "materialTitle", field(origin.materialTitle()),
                "intro", practice == null ? "" : field(practice.intro()),
                "practice", practice == null ? "" : field(practice.text())));
        return message(xml, "", "");
    }

    public static String attachments(AttachmentContext attachments) {
        return message("", "", attachmentXml(attachments));
    }

    private static String attachmentXml(AttachmentContext attachments) {
        var entries = IntStream.range(0, attachments.entries().size()).mapToObj(i -> {
            var entry = attachments.entries().get(i);
            return Map.of("index", i + 1, "filename", field(entry.filename()), "mediaType", field(entry.mediaType()),
                    "text", field(entry.text()), "images", numbers(entry.imageNumbers()));
        }).toList();
        var notices = attachments.notices().stream().map(notice -> Map.of(
                "kind", notice.kind().name().toLowerCase(Locale.ROOT),
                "filename", field(notice.filename()), "reason", notice.reason())).toList();
        return PromptTemplate.ATTACHMENTS.render(Map.of("version", attachments.version(), "attachments", entries,
                "hasNotices", !notices.isEmpty(), "notices", notices));
    }

    public static String evidence(RagContext rag, RagPipeline.EvidenceStatus status,
            List<String> uncoveredFacts, List<SectionPassage> sections, AttachmentContext media) {
        var excerpts = sections.stream().map(section ->
                Map.of("title", field(section.title()), "text", field(section.text()))).toList();
        var entries = rag.entries().stream().map(entry -> Map.of("number", entry.number(),
                "title", field(entry.title()), "locator", field(entry.locator()),
                "text", field(entry.text()), "images", numbers(entry.imageNumbers()))).toList();
        var allowed = rag.allowedCitationNumbers();
        String missing = uncoveredFacts == null ? "" : uncoveredFacts.stream()
                .filter(fact -> fact != null && !fact.isBlank()).collect(Collectors.joining(" | "));
        String xml = PromptTemplate.RAG.render(Map.of(
                "version", rag.version(), "sections", excerpts, "hasSections", !excerpts.isEmpty(),
                "available", !excerpts.isEmpty() || !entries.isEmpty(),
                "weak", status == RagPipeline.EvidenceStatus.WEAK_RELEVANCE,
                "allowed", numbers(allowed), "example", numbers(allowed.stream().limit(2).toList()),
                "entries", entries, "missing", missing));
        return message("", xml, media.notices().isEmpty() ? "" : attachmentXml(media));
    }

    private static String message(String origin, String rag, String attachments) {
        return PromptTemplate.MESSAGE.render(Map.of("version", VERSION,
                "origin", origin, "rag", rag, "attachments", attachments));
    }

    private static String field(String value) {
        return value == null || value.isBlank() ? "" : value;
    }

    private static String numbers(List<Integer> values) {
        return values.stream().filter(Objects::nonNull).map(String::valueOf).collect(Collectors.joining(","));
    }
}
