package io.github.iy88.project2.qa.stream;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;

import jakarta.persistence.EntityManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Read-only projection of parts and citations for snapshots and feedback evidence. */
public final class JpaContentReader implements QaPorts.ContentReader, QaAnswerBasisReader {
    private static final String CITATION_COLUMNS = "SELECT citation_id, answer_version_id, material_id,"
            + " material_version_id, material_file_id, title_snapshot, file_name_snapshot,"
            + " course_title_snapshot, CAST(locator_snapshot AS text) AS locator_snapshot, ordinal"
            + " FROM public.qa_citation";

    private final EntityManager em;
    private final StreamPayloadCodec codec;

    public JpaContentReader(EntityManager em, StreamPayloadCodec codec) {
        this.em = Objects.requireNonNull(em, "em is required");
        this.codec = Objects.requireNonNull(codec, "codec is required");
    }

    @Override
    public List<QaPorts.AnswerPart> parts(UUID answerVersionId) {
        if (answerVersionId == null) {
            return List.of();
        }
        @SuppressWarnings("unchecked")
        List<Object[]> rows = em.createNativeQuery("SELECT id, kind, markdown FROM public.qa_answer_part"
                + " WHERE answer_version_id = ? ORDER BY ordinal")
                .setParameter(1, answerVersionId).getResultList();
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<UUID>> citations = partCitations(answerVersionId);
        List<QaPorts.AnswerPart> parts = new ArrayList<>(rows.size());
        for (Object[] row : rows) {
            UUID partId = uuid(row[0]);
            String kind = (String) row[1];
            String markdown = row[2] == null ? "" : row[2].toString();
            parts.add(new QaPorts.AnswerPart(partId, QaPorts.PartKind.valueOf(kind), markdown,
                    citations.getOrDefault(partId, List.of())));
        }
        return List.copyOf(parts);
    }

    private Map<UUID, List<UUID>> partCitations(UUID answerVersionId) {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = em.createNativeQuery("SELECT pc.part_id, pc.citation_id"
                + " FROM public.qa_part_citation pc JOIN public.qa_answer_part p ON p.id = pc.part_id"
                + " WHERE p.answer_version_id = ?"
                + " ORDER BY pc.part_id, pc.ordinal NULLS LAST, pc.citation_id")
                .setParameter(1, answerVersionId).getResultList();
        Map<UUID, List<UUID>> citations = new LinkedHashMap<>();
        for (Object[] row : rows) {
            citations.computeIfAbsent(uuid(row[0]), ignored -> new ArrayList<>()).add(uuid(row[1]));
        }
        return citations;
    }

    @Override
    public List<QaPorts.CitationRecord> citationsByAnswer(UUID answerVersionId) {
        if (answerVersionId == null) {
            return List.of();
        }
        @SuppressWarnings("unchecked")
        List<Object[]> rows = em.createNativeQuery(CITATION_COLUMNS
                + " WHERE answer_version_id = ? ORDER BY ordinal NULLS LAST, citation_id")
                .setParameter(1, answerVersionId).getResultList();
        return rows.stream().map(this::citationRecord).toList();
    }

    @Override
    public Optional<QaPorts.CitationRecord> citation(UUID citationId) {
        if (citationId == null) {
            return Optional.empty();
        }
        @SuppressWarnings("unchecked")
        List<Object[]> rows = em.createNativeQuery(CITATION_COLUMNS + " WHERE citation_id = ?")
                .setParameter(1, citationId).getResultList();
        return rows.stream().findFirst().map(this::citationRecord);
    }

    @Override
    public List<QaPorts.CitationRecord> citationsByIds(Collection<UUID> citationIds) {
        if (citationIds == null || citationIds.isEmpty()) {
            return List.of();
        }
        List<UUID> ids = List.copyOf(citationIds);
        String placeholders = String.join(", ", java.util.Collections.nCopies(ids.size(), "?"));
        var query = em.createNativeQuery(CITATION_COLUMNS + " WHERE citation_id IN (" + placeholders
                + ") ORDER BY ordinal NULLS LAST, citation_id");
        for (int index = 0; index < ids.size(); index++) {
            query.setParameter(index + 1, ids.get(index));
        }
        @SuppressWarnings("unchecked")
        List<Object[]> rows = query.getResultList();
        return rows.stream().map(this::citationRecord).toList();
    }

    @Override
    public List<QaBasisEntry> readAnswerBasis(UUID answerVersionId) {
        if (answerVersionId == null) {
            return List.of();
        }
        @SuppressWarnings("unchecked")
        List<Object[]> rows = em.createNativeQuery("SELECT b.material_version_id,"
                + " COALESCE(b.material_id, (SELECT c.material_id FROM public.qa_citation c"
                + " WHERE c.answer_version_id = b.answer_version_id"
                + " AND c.material_version_id = b.material_version_id"
                + " ORDER BY c.ordinal NULLS LAST, c.citation_id LIMIT 1)) AS material_id"
                + " FROM public.qa_answer_basis b WHERE b.answer_version_id = ?"
                + " ORDER BY b.material_version_id")
                .setParameter(1, answerVersionId).getResultList();
        if (rows.isEmpty()) {
            rows = legacyBasisRows(answerVersionId);
        }
        List<QaBasisEntry> entries = new ArrayList<>(rows.size());
        for (Object[] row : rows) {
            UUID versionId = uuid(row[0]);
            if (versionId != null) {
                entries.add(new QaBasisEntry(uuid(row[1]), versionId));
            }
        }
        return List.copyOf(entries);
    }

    @SuppressWarnings("unchecked")
    private List<Object[]> legacyBasisRows(UUID answerVersionId) {
        return em.createNativeQuery("SELECT DISTINCT ON (material_version_id) material_version_id,"
                + " material_id FROM public.qa_citation WHERE answer_version_id = ?"
                + " ORDER BY material_version_id, ordinal NULLS LAST, citation_id")
                .setParameter(1, answerVersionId).getResultList();
    }

    private QaPorts.CitationRecord citationRecord(Object[] row) {
        Integer ordinal = row[9] instanceof Number number ? number.intValue() + 1 : null;
        return new QaPorts.CitationRecord(uuid(row[0]), uuid(row[1]), uuid(row[2]), uuid(row[3]),
                uuid(row[4]), text(row[5]), text(row[6]), text(row[7]), locators(text(row[8])), null, ordinal);
    }

    private List<QaPorts.Locator> locators(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        JsonNode root = codec.readTree(json);
        JsonNode array = root;
        if (root != null && root.isObject() && root.has("locators")) {
            array = root.get("locators");
        }
        if (array == null || array.isNull()) {
            return List.of();
        }
        List<QaPorts.Locator> result = new ArrayList<>();
        if (array.isArray()) {
            for (JsonNode node : array) {
                addLocator(result, node);
            }
        } else if (array.isObject()) {
            addLocator(result, array);
        }
        List<QaViews.LocatorView> valid = QaCitationLocators.sanitize(result.stream()
                .map(locator -> new QaViews.LocatorView(locator.unitRef(), locator.start(),
                        locator.end()))
                .toList());
        return valid.stream().map(locator -> new QaPorts.Locator(locator.unitRef(),
                locator.start(), locator.end())).toList();
    }

    private static void addLocator(List<QaPorts.Locator> result, JsonNode node) {
        if (node == null || !node.isObject()) {
            return;
        }
        String unitRef = node.hasNonNull("unitRef") ? node.get("unitRef").asText() : null;
        Integer start = locatorOffset(node, "start");
        Integer end = locatorOffset(node, "end");
        QaViews.LocatorView valid = QaCitationLocators.valid(unitRef, start, end);
        if (valid != null) {
            result.add(new QaPorts.Locator(valid.unitRef(), valid.start(), valid.end()));
        }
    }

    private static Integer locatorOffset(JsonNode node, String field) {
        if (!node.hasNonNull(field)) {
            return null;
        }
        JsonNode value = node.get(field);
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            return -1;
        }
        return value.intValue();
    }

    private static UUID uuid(Object value) {
        if (value == null) {
            return null;
        }
        return value instanceof UUID id ? id : UUID.fromString(value.toString());
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }
}
