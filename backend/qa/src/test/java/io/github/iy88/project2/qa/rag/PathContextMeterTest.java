package io.github.iy88.project2.qa.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class PathContextMeterTest {
    private static final UUID OWNER = UUID.fromString("30000000-0000-4000-8000-000000000021");
    private static final UUID SESSION = UUID.fromString("30000000-0000-4000-8000-000000000022");
    private static final RagPipeline.ModelLimits LIMITS = new RagPipeline.ModelLimits(1000, 900, 100);

    @Test
    void countsSystemHistoryAndPendingQuestionThroughPublicPathReader() {
        UUID questionId = UUID.randomUUID();
        UUID answerId = UUID.randomUUID();
        List<QaPorts.MessageRef> refs = List.of(QaPorts.MessageRef.user(questionId),
                QaPorts.MessageRef.assistant(answerId));
        List<List<QaPorts.MessageRef>> requested = new ArrayList<>();
        PathContextReader reader = (sessionId, orderedPath) -> {
            assertThat(sessionId).isEqualTo(SESSION);
            requested.add(orderedPath);
            return path(List.of(
                    new QaPorts.FrozenMessage("USER", questionId, "hi", List.of()),
                    new QaPorts.FrozenMessage("ASSISTANT", answerId, "ok", List.of())));
        };
        PathContextMeter meter = new PathContextMeter(reader, new ExactCounter(), "sys", LIMITS);

        QaViews.ContextUsage usage = meter.preflight(SESSION, refs, "q", List.of()).usage();

        assertThat(requested).containsExactly(refs);
        // 8 request + 4 * (8 message + 4 part) + text tokens (sys=3, hi=2, ok=2, q=1).
        assertThat(usage.usedInputTokens()).isEqualTo(64L);
        assertThat(usage.contextLimitTokens()).isEqualTo(1000L);
        assertThat(usage.effectiveInputLimitTokens()).isEqualTo(900L);
        assertThat(usage.remainingInputTokens()).isEqualTo(836L);
        assertThat(usage.maxOutputTokens()).isEqualTo(100L);
        assertThat(usage.countKind()).isEqualTo("EXACT");
        assertThat(usage.nonThinkingInputLimitTokens()).isNull();
    }

    @Test
    void distinguishesMissingProviderUsageFromAStoreException() {
        var path = List.of(QaPorts.MessageRef.assistant(UUID.randomUUID()));
        var missing = new PathContextMeter(null, "sys", LIMITS, null, id -> null);
        assertUnavailable(missing.measure(SESSION, path, null, List.of()));
        var broken = new PathContextMeter(null, "sys", LIMITS, null, id -> {
            throw new IllegalStateException("receipt read failed");
        });
        assertThatThrownBy(() -> broken.measure(SESSION, path, null, List.of()))
                .isInstanceOf(IllegalStateException.class).hasMessage("receipt read failed");
    }

    @Test
    void reportsBothEffectiveLimitsWithOnePathMeasurement() {
        List<List<QaPorts.MessageRef>> requested = new ArrayList<>();
        PathContextReader reader = (sessionId, orderedPath) -> {
            requested.add(orderedPath);
            return path(List.of());
        };
        var nonThinking = new RagPipeline.ModelLimits(1500, 1400, 100);
        PathContextMeter meter = new PathContextMeter(reader, "sys", LIMITS, nonThinking);

        var preflight = meter.preflight(SESSION, List.of(), "q", List.of(UUID.randomUUID()));

        assertThat(requested).containsExactly(List.of());
        assertThat(preflight.disposition()).isEqualTo(QaPorts.ContextPreflightDisposition.DEFERRED_ATTACHMENT);
        assertThat(preflight.usage().usedInputTokens()).isEqualTo(36L);
        assertThat(preflight.usage().effectiveInputLimitTokens()).isEqualTo(900L);
        assertThat(preflight.usage().nonThinkingInputLimitTokens()).isEqualTo(1400L);
        assertThat(preflight.usage().remainingInputTokens()).isEqualTo(864L);
    }

    @Test
    void preflightExcludesBlankPendingQuestion() {
        List<QaPorts.MessageRef> refs = List.of(QaPorts.MessageRef.user(UUID.randomUUID()));
        PathContextReader reader = (sessionId, orderedPath) -> path(List.of(
                new QaPorts.FrozenMessage("USER", UUID.randomUUID(), "hi", List.of()),
                new QaPorts.FrozenMessage("ASSISTANT", UUID.randomUUID(), "ok", List.of())));
        PathContextMeter meter = new PathContextMeter(reader, new ExactCounter(), "sys", LIMITS);

        QaViews.ContextUsage usage = meter.preflight(SESSION, refs, null, List.of()).usage();

        // 8 request + 3 * (8 message + 4 part) + text tokens (sys=3, hi=2, ok=2).
        assertThat(usage.usedInputTokens()).isEqualTo(51L);
    }

    @Test
    void failsClosedWhenPathAttachmentsOrCountingAreUnavailable() {
        List<QaPorts.MessageRef> refs = List.of(QaPorts.MessageRef.user(UUID.randomUUID()));
        assertUnavailable(new PathContextMeter(null, new ExactCounter(), "sys", LIMITS)
                .preflight(SESSION, refs, null, List.of()).usage());

        PathContextReader nullPath = (sessionId, orderedPath) -> null;
        assertUnavailable(new PathContextMeter(nullPath, new ExactCounter(), "sys", LIMITS)
                .preflight(SESSION, refs, null, List.of()).usage());

        PathContextMeter noLimits = new PathContextMeter((sessionId, orderedPath) -> path(List.of()), new ExactCounter(), "sys", null);
        assertUnavailable(noLimits.preflight(SESSION, refs, null, List.of()).usage());

        AtomicBoolean called = new AtomicBoolean();
        PathContextReader reader = (sessionId, orderedPath) -> {
            called.set(true);
            return path(List.of());
        };
        PathContextMeter withAttachments = new PathContextMeter(reader, new ExactCounter(), "sys", LIMITS);
        assertUnavailable(withAttachments.measure(SESSION, refs, null,
                List.of(UUID.randomUUID())));
        assertThat(called).isFalse();

        PathContextReader failing = (sessionId, orderedPath) -> {
            throw new IllegalStateException("session store unavailable");
        };
        assertUnavailable(new PathContextMeter(failing, new ExactCounter(), "sys", LIMITS)
                .preflight(SESSION, refs, null, List.of()).usage());

        TokenCounter failingCounter = new TokenCounter() {
            @Override
            public Count countText(String text) {
                throw new IllegalStateException("tokenizer unavailable");
            }

            @Override
            public Count countImage(String mediaType, byte[] contentBytes, String locator) {
                return new Count(1L, QaPorts.CountKind.EXACT);
            }
        };
        PathContextMeter failingMeter = new PathContextMeter((sessionId, orderedPath) -> path(List.of()), failingCounter, "sys", LIMITS);
        assertUnavailable(failingMeter.preflight(SESSION, refs, null, List.of()).usage());
    }

    private static void assertUnavailable(QaViews.ContextUsage usage) {
        assertThat(usage.countKind()).isEqualTo("UNAVAILABLE");
        assertThat(usage.usedInputTokens()).isNull();
        assertThat(usage.contextLimitTokens()).isNull();
        assertThat(usage.effectiveInputLimitTokens()).isNull();
        assertThat(usage.remainingInputTokens()).isNull();
        assertThat(usage.maxOutputTokens()).isNull();
        assertThat(usage.nonThinkingInputLimitTokens()).isNull();
    }

    private static QaPorts.FrozenPath path(List<QaPorts.FrozenMessage> messages) {
        return new QaPorts.FrozenPath(OWNER, new QaPorts.OriginSnapshot(QaPorts.OriginType.DIRECT, null, null, null, new QaViews.TitleSnapshots("course", null, null)), 2L, messages, Set.of(), List.of(), false, false);
    }

    private static final class ExactCounter implements TokenCounter {
        @Override
        public Count countText(String text) {
            return new Count(text.codePoints().count(), QaPorts.CountKind.EXACT);
        }

        @Override
        public Count countImage(String mediaType, byte[] contentBytes, String locator) {
            return new Count(1L, QaPorts.CountKind.EXACT);
        }
    }
}
