package io.github.iy88.project2.qa.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.qa.QaPorts;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RetrievalPlanParserTest {
    @Test
    void parsesStructuredPlanWithOriginalQuestionFirstAndFacts() {
        String output = "{\"subqueries\":[{\"query\":\"时长是多少\",\"facts\":[\"答辩时长\"]},"
                + "{\"query\":\"原问题\",\"facts\":[\"总评\"]},{\"query\":\"实现分值\"}]}";
        RetrievalPlanParser.Parsed parsed = RetrievalPlanParser.parse(output, "原问题", 4);
        assertThat(parsed.fallback()).isFalse();
        assertThat(parsed.fallbackReason()).isNull();
        assertThat(parsed.queries()).extracting(RetrievalPlan.QueryPlan::query)
                .containsExactly("原问题", "时长是多少", "实现分值");
        assertThat(parsed.queries().getFirst().facts()).containsExactly("总评");
        assertThat(parsed.queries().get(1).facts()).containsExactly("答辩时长");
    }

    @Test
    void acceptsStringSubqueriesAndTruncatesToConfiguredBound() {
        RetrievalPlanParser.Parsed parsed = RetrievalPlanParser.parse(
                "{\"subqueries\":[\"子一\",\"子二\"]}", "原问题", 2);
        assertThat(parsed.fallback()).isFalse();
        assertThat(parsed.queries()).extracting(RetrievalPlan.QueryPlan::query)
                .containsExactly("原问题", "子一");
    }

    @Test
    void rejectsInvalidStructureAndOversizedSubqueryCountToSimpleFallback() {
        assertFallback("{invalid", "原问题", RetrievalPlanParser.INVALID_STRUCTURE);
        assertFallback("[]", "原问题", RetrievalPlanParser.INVALID_STRUCTURE);
        assertFallback("{\"subqueries\":[]}", "原问题", RetrievalPlanParser.EMPTY_PLAN);
        assertFallback("{\"subqueries\":[\"\"]}", "原问题", RetrievalPlanParser.INVALID_STRUCTURE);
        assertFallback("{\"subqueries\":[{\"query\":\"q\",\"extra\":1}]}", "原问题",
                RetrievalPlanParser.INVALID_STRUCTURE);
        assertFallback("{\"subqueries\":[\"a\",\"b\",\"c\"],\"other\":true}", "原问题",
                RetrievalPlanParser.INVALID_STRUCTURE);
        assertFallback("{\"subqueries\":[\"a\",\"b\",\"c\"]}", "原问题",
                RetrievalPlanParser.TOO_MANY_SUBQUERIES, 2);
        assertFallback("{\"subqueries\":[{\"query\":\"q\",\"facts\":[1]}]}", "原问题",
                RetrievalPlanParser.INVALID_STRUCTURE);
        assertFallback("{\"subqueries\":null}", "原问题", RetrievalPlanParser.EMPTY_PLAN);
    }

    @Test
    void blankQuestionFallbackIsExplicitlyEmptyRatherThanUnknown() {
        RetrievalPlanParser.Parsed parsed = RetrievalPlanParser.fallback("  ", "PLAN_NO_QUESTION");
        assertThat(parsed.fallback()).isTrue();
        assertThat(parsed.fallbackReason()).isEqualTo("PLAN_NO_QUESTION");
        assertThat(parsed.queries()).isEmpty();
    }

    @Test
    void validatesRetrievalOptionsAndFrozenQueryRewriteNarrowing() {
        assertThat(new RetrievalOptions(null, false, 0.0).historyEnhancementActive()).isFalse();
        assertThat(new RetrievalOptions(0.5, true, 0.25).rerankMinScore()).isEqualTo(0.5);
        assertThatThrownBy(() -> new RetrievalOptions(-0.1, false, 0.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetrievalOptions(1.1, false, 0.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetrievalOptions(Double.NaN, false, 0.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetrievalOptions(null, false, 1.5))
                .isInstanceOf(IllegalArgumentException.class);
        QaPorts.FrozenPath legacy = new QaPorts.FrozenPath(UUID.randomUUID(), null, 0L, java.util.List.of(),
                Set.of(), java.util.List.of());
        assertThat(legacy.requestedQueryRewriteEnabled()).isFalse();
        assertThat(legacy.effectiveQueryRewriteEnabled()).isFalse();
        QaPorts.FrozenPath denied = new QaPorts.FrozenPath(UUID.randomUUID(), null, 0L,
                java.util.List.of(), Set.of(), java.util.List.of(), false, true);
        assertThat(denied.effectiveQueryRewriteEnabled()).isFalse();
        assertThat(denied.queryRewriteEnabled()).isFalse();
        QaPorts.FrozenPath enabled = new QaPorts.FrozenPath(UUID.randomUUID(), null, 0L,
                java.util.List.of(), Set.of(), java.util.List.of(), true, true);
        assertThat(enabled.effectiveQueryRewriteEnabled()).isTrue();
    }

    private static void assertFallback(String output, String question, String reason) {
        assertFallback(output, question, reason, 4);
    }

    private static void assertFallback(String output, String question, String reason, int max) {
        RetrievalPlanParser.Parsed parsed = RetrievalPlanParser.parse(output, question, max);
        assertThat(parsed.fallback()).isTrue();
        assertThat(parsed.fallbackReason()).isEqualTo(reason);
        assertThat(parsed.queries()).extracting(RetrievalPlan.QueryPlan::query)
                .containsExactly(question);
    }
}
