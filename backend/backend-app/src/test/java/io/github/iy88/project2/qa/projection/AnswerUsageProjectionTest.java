package io.github.iy88.project2.qa.projection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.model.AnswerUsage;
import io.github.iy88.project2.qa.QaViews;
import java.util.UUID;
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
    void propagatesStorageFailuresInsteadOfReportingMissingProviderUsage() {
        assertThatThrownBy(() -> new AnswerUsageProjection(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new AnswerUsageProjection(id -> null).readAnswerUsage(ANSWER))
                .isInstanceOf(NullPointerException.class);
        AnswerUsageProjection projection = new AnswerUsageProjection(id -> {
            throw new IllegalStateException("model attempt store unavailable");
        });
        assertThatThrownBy(() -> projection.readAnswerUsage(ANSWER))
                .isInstanceOf(IllegalStateException.class).hasMessage("model attempt store unavailable");
    }
}
