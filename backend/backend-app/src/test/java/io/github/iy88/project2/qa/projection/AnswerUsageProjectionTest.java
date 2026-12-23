package io.github.iy88.project2.qa.projection;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.model.AnswerUsage;
import io.github.iy88.project2.qa.QaViews;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class AnswerUsageProjectionTest {
    private static final UUID ANSWER = UUID.fromString("30000000-0000-4000-8000-000000000031");

    @Test
    void mapsModelAggregateStatusesAndValues() {
        AnswerUsageProjection projection = new AnswerUsageProjection(answerId -> {
            assertThat(answerId).isEqualTo(ANSWER);
            return new AnswerUsage(120L, 45L, null, AnswerUsage.FieldStatus.KNOWN,
                    AnswerUsage.FieldStatus.PARTIAL, AnswerUsage.FieldStatus.UNKNOWN);
        });

        QaViews.QueryTokenUsage usage = projection.readAnswerUsage(ANSWER);

        assertThat(usage).isEqualTo(new QaViews.QueryTokenUsage(120L, 45L, null, "KNOWN",
                "PARTIAL", "UNKNOWN"));
    }

    @Test
    void failsClosedAsUnknownWithoutReaderResultOrIdentity() {
        assertThat(new AnswerUsageProjection(null).readAnswerUsage(ANSWER))
                .isEqualTo(QaViews.QueryTokenUsage.unknown());

        AtomicBoolean called = new AtomicBoolean();
        AnswerUsageProjection projection = new AnswerUsageProjection(answerId -> {
            called.set(true);
            return AnswerUsage.pending();
        });
        assertThat(projection.readAnswerUsage(null)).isEqualTo(QaViews.QueryTokenUsage.unknown());
        assertThat(called).isFalse();

        assertThat(new AnswerUsageProjection(answerId -> null).readAnswerUsage(ANSWER))
                .isEqualTo(QaViews.QueryTokenUsage.unknown());
        assertThat(new AnswerUsageProjection(answerId -> {
            throw new IllegalStateException("model attempt store unavailable");
        }).readAnswerUsage(ANSWER)).isEqualTo(QaViews.QueryTokenUsage.unknown());
    }
}
