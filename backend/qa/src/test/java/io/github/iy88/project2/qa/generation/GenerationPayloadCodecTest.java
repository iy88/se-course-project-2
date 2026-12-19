package io.github.iy88.project2.qa.generation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class GenerationPayloadCodecTest {
    private final GenerationPayloadCodec codec = new GenerationPayloadCodec();

    @Test
    void roundTripsModelTaskAndCompletionPayloadsIncludingOptionalResultRef() {
        GenerationPayloads.ModelTask task = new GenerationPayloads.ModelTask(
                UUID.randomUUID(), UUID.randomUUID(), 3);
        GenerationPayloads.ModelCompleted completed = new GenerationPayloads.ModelCompleted(
                task.taskId(), UUID.randomUUID(), "SUCCEEDED", "result-1");
        GenerationPayloads.ModelCompleted failed = new GenerationPayloads.ModelCompleted(
                UUID.randomUUID(), UUID.randomUUID(), "FAILED", null);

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
        String taskJson = codec.encodeModelTask(new GenerationPayloads.ModelTask(taskId, itemId, 1));
        String completedJson = codec.encodeModelCompleted(new GenerationPayloads.ModelCompleted(
                taskId, businessRef, "SUCCEEDED", "result-1"));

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
        assertThatThrownBy(() -> new GenerationPayloads.ModelCompleted(
                taskId, businessRef, "FAILED", " "))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
