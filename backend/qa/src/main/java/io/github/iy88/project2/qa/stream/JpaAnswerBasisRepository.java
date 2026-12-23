package io.github.iy88.project2.qa.stream;

import io.github.iy88.project2.qa.QaPorts;

import jakarta.persistence.EntityManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Reads the persisted actual-sent basis and stored source metadata in original ordinal order.
 * Sent sources are independent from legal citations; authorization checks only the citations
 * that are both stored for this answer and referenced by legal body markers.
 */
public final class JpaAnswerBasisRepository implements QaAnswerBasisReader {
    static final String CITATION_COLUMNS = "SELECT citation_id, answer_version_id, material_id,"
            + " material_version_id, material_file_id, title_snapshot, file_name_snapshot,"
            + " course_title_snapshot, CAST(locator_snapshot AS text) AS locator_snapshot, ordinal"
            + " FROM public.qa_citation";

    private final EntityManager em;
    private final StreamPayloadCodec codec;

    public JpaAnswerBasisRepository(EntityManager em, StreamPayloadCodec codec) {
        this.em = Objects.requireNonNull(em, "em is required");
        this.codec = Objects.requireNonNull(codec, "codec is required");
    }

    @Override
    public List<QaBasisEntry> readAnswerBasis(UUID answerVersionId) {
        if (answerVersionId == null) {
            return List.of();
        }
        @SuppressWarnings("unchecked")
        List<Object[]> rows = em.createNativeQuery("""
                SELECT b.material_version_id, b.material_id
                FROM public.qa_answer_basis b
                LEFT JOIN LATERAL (
                    SELECT c.ordinal
                    FROM public.qa_citation c
                    WHERE c.answer_version_id = b.answer_version_id
                      AND c.material_version_id = b.material_version_id
                    ORDER BY c.ordinal
                    LIMIT 1
                ) c ON TRUE
                WHERE b.answer_version_id = ?
                ORDER BY c.ordinal NULLS LAST, b.material_version_id
                """).setParameter(1, answerVersionId).getResultList();
        if (rows.isEmpty()) {
            return List.of();
        }
        List<QaBasisEntry> entries = new ArrayList<>(rows.size());
        for (Object[] row : rows) {
            entries.add(new QaBasisEntry(uuid(row[1]), uuid(row[0])));
        }
        return List.copyOf(entries);
    }

    public List<QaPorts.CitationRecord> sentSources(UUID answerVersionId) {
        if (answerVersionId == null) {
            return List.of();
        }
        @SuppressWarnings("unchecked")
        List<Object[]> rows = em.createNativeQuery(CITATION_COLUMNS
                + " WHERE answer_version_id = ? ORDER BY ordinal")
                .setParameter(1, answerVersionId).getResultList();
        return rows.stream().map(this::citationRecord).toList();
    }

    public QaPorts.CitationRecord citationRecord(Object[] row) {
        int ordinal = ((Number) row[9]).intValue() + 1;
        return new QaPorts.CitationRecord(uuid(row[0]), uuid(row[1]), uuid(row[2]), uuid(row[3]),
                uuid(row[4]), text(row[5]), text(row[6]), text(row[7]), locators(text(row[8])),
                null, ordinal);
    }

    List<QaPorts.CitationRecord> sentSourcesForAnswers(List<UUID> answerVersionIds) {
        return citationRowsIn("answer_version_id", answerVersionIds).stream()
                .map(this::citationRecord).toList();
    }

    public List<Object[]> citationRowsByIds(Collection<UUID> citationIds) {
        return citationRowsIn("citation_id", citationIds);
    }

    private List<Object[]> citationRowsIn(String column, Collection<UUID> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        List<UUID> ids = List.copyOf(values);
        String placeholders = String.join(", ", Collections.nCopies(ids.size(), "?"));
        var query = em.createNativeQuery(CITATION_COLUMNS + " WHERE " + column + " IN (" + placeholders
                + ") ORDER BY ordinal, citation_id");
        for (int index = 0; index < ids.size(); index++) {
            query.setParameter(index + 1, ids.get(index));
        }
        @SuppressWarnings("unchecked")
        List<Object[]> rows = query.getResultList();
        return rows;
    }

    public java.util.Optional<QaPorts.CitationRecord> citation(UUID citationId) {
        if (citationId == null) {
            return java.util.Optional.empty();
        }
        @SuppressWarnings("unchecked")
        List<Object[]> rows = em.createNativeQuery(CITATION_COLUMNS + " WHERE citation_id = ?")
                .setParameter(1, citationId).getResultList();
        return rows.stream().findFirst().map(this::citationRecord);
    }

    private List<QaPorts.Locator> locators(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        var root = codec.readTree(json);
        var array = root;
        if (root != null && root.isObject() && root.has("locators")) {
            array = root.get("locators");
        }
        if (array == null || array.isNull()) {
            return List.of();
        }
        List<QaPorts.Locator> result = new ArrayList<>();
        if (array.isArray()) {
            for (var node : array) {
                addLocator(result, node);
            }
        } else if (array.isObject()) {
            addLocator(result, array);
        }
        List<io.github.iy88.project2.qa.QaViews.LocatorView> valid =
                QaCitationLocators.sanitize(result.stream()
                        .map(locator -> new io.github.iy88.project2.qa.QaViews.LocatorView(
                                locator.unitRef(), locator.start(), locator.end()))
                        .toList());
        return valid.stream().map(locator -> new QaPorts.Locator(locator.unitRef(),
                locator.start(), locator.end())).toList();
    }

    private static void addLocator(List<QaPorts.Locator> result,
            com.fasterxml.jackson.databind.JsonNode node) {
        if (node == null || !node.isObject()) {
            return;
        }
        String unitRef = node.hasNonNull("unitRef") ? node.get("unitRef").asText() : null;
        Integer start = locatorOffset(node, "start");
        Integer end = locatorOffset(node, "end");
        var valid = QaCitationLocators.valid(unitRef, start, end);
        if (valid != null) {
            result.add(new QaPorts.Locator(valid.unitRef(), valid.start(), valid.end()));
        }
    }

    private static Integer locatorOffset(com.fasterxml.jackson.databind.JsonNode node, String field) {
        if (!node.hasNonNull(field)) {
            return null;
        }
        var value = node.get(field);
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            return -1;
        }
        return value.intValue();
    }

    static UUID uuid(Object value) {
        if (value == null) {
            return null;
        }
        return value instanceof UUID id ? id : UUID.fromString(value.toString());
    }

    static String text(Object value) {
        return value == null ? null : value.toString();
    }
}
