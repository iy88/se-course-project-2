package io.github.iy88.project2.qa.generation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.qa.QaGenerationOptions;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GenerationPayloadCodecTest {
    private final GenerationPayloadCodec codec = new GenerationPayloadCodec();
    private static final QaGenerationOptions.Frozen FROZEN = QaGenerationOptions.resolve(
            new QaGenerationOptions.Request(true, QaGenerationOptions.ThinkingLevel.OFF),
            QaGenerationOptions.Policy.dashScopeVerified()).frozen();

    @Test
    void roundTripsModelTaskAndCompletionPayloadsIncludingOptionalResultRef() {
        GenerationPayloads.ModelTask task = new GenerationPayloads.ModelTask(UUID.randomUUID(), UUID.randomUUID(), 3, FROZEN);
        GenerationPayloads.ModelCompleted completed = new GenerationPayloads.ModelCompleted(task.taskId(), UUID.randomUUID(), "SUCCEEDED", "result-1");
        GenerationPayloads.ModelCompleted failed = new GenerationPayloads.ModelCompleted(UUID.randomUUID(), UUID.randomUUID(), "FAILED", null);

        assertThat(codec.decodeModelTask(codec.encodeModelTask(task))).isEqualTo(task);
        assertThat(codec.decodeModelCompleted(codec.encodeModelCompleted(completed))).isEqualTo(completed);
        assertThat(codec.decodeModelCompleted(codec.encodeModelCompleted(failed))).isEqualTo(failed);
        assertThat(failed.resultRef()).isNull();
    }

    @Test
    void rejectsMalformedTrailingUnknownAndMissingPayloadFields() {
        UUID taskId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        UUID businessRef = UUID.randomUUID();
        String taskJson = codec.encodeModelTask(new GenerationPayloads.ModelTask(taskId, itemId, 1, FROZEN));
        String completedJson = codec.encodeModelCompleted(new GenerationPayloads.ModelCompleted(taskId, businessRef, "SUCCEEDED", "result-1"));

        for (String invalid : new String[] {null, "", "not json", "[]", "{}", taskJson + " {}",
                "{\"taskId\":\"" + taskId + "\",\"itemId\":\"" + itemId
                        + "\",\"dispatchNo\":1,\"extra\":true}"}) {
            assertThatThrownBy(() -> codec.decodeModelTask(invalid))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> codec.decodeModelTask(
                taskJson.replace("\"dispatchNo\":1", "\"dispatchNo\":0")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> codec.decodeModelCompleted(
                completedJson.replace("SUCCEEDED", "")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> codec.decodeModelCompleted(
                completedJson.replace("\"result-1\"", "\" \"")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> codec.decodeModelCompleted(completedJson + " {}"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GenerationPayloads.ModelCompleted(taskId, businessRef, "FAILED", " "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void roundTripsFrozenOptionsAndRejectsPayloadsWithoutOptions() {
        UUID taskId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        QaGenerationOptions.Frozen frozen = QaGenerationOptions.resolve(
                new QaGenerationOptions.Request(true, QaGenerationOptions.ThinkingLevel.OFF),
                QaGenerationOptions.Policy.dashScopeVerified()).frozen();
        GenerationPayloads.ModelTask task = new GenerationPayloads.ModelTask(taskId, itemId, 2, frozen);

        assertThat(codec.decodeModelTask(codec.encodeModelTask(task))).isEqualTo(task);

        String withoutOptions = "{\"taskId\":\"" + taskId + "\",\"itemId\":\"" + itemId
                + "\",\"dispatchNo\":1}";
        assertThatThrownBy(() -> codec.decodeModelTask(withoutOptions))
                .isInstanceOf(IllegalArgumentException.class);
        String generationWithoutOptions = "{\"generationId\":\"" + UUID.randomUUID()
                + "\",\"stageRevision\":0,\"dispatchNo\":1}";
        assertThatThrownBy(() -> codec.decodeTask(generationWithoutOptions))
                .isInstanceOf(IllegalArgumentException.class);

        GenerationPayloads.GenerationTask withOptions = new GenerationPayloads.GenerationTask(UUID.randomUUID(), 1, 2, frozen);
        assertThat(codec.decodeTask(codec.encodeTask(withOptions))).isEqualTo(withOptions);
        assertThatThrownBy(() -> new QaGenerationOptions.Frozen(true, "LOW", " ", frozen.fingerprint()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
