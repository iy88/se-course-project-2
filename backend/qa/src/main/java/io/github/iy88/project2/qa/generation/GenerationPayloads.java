package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.qa.QaGenerationOptions;
import java.util.Objects;
import java.util.UUID;

/** Compact frozen references carried in MessageEnvelope.payloadRef; never contains answer text. */
public final class GenerationPayloads {
    private GenerationPayloads() {
    }

    public record GenerationTask(UUID generationId, long stageRevision, int dispatchNo,
            QaGenerationOptions.Frozen options) {
        public GenerationTask {
            Objects.requireNonNull(generationId, "generationId");
            if (stageRevision < 0 || dispatchNo < 1) {
                throw new IllegalArgumentException("generation task coordinates are invalid");
            }
        }

        public GenerationTask(UUID generationId, long stageRevision, int dispatchNo) {
            this(generationId, stageRevision, dispatchNo, null);
        }
    }

    public record Deadline(UUID generationId, long deadlineEpochMs) {
        public Deadline {
            Objects.requireNonNull(generationId, "generationId");
        }
    }

    public record ModelTask(UUID taskId, UUID itemId, int dispatchNo,
            QaGenerationOptions.Frozen options) {
        public ModelTask {
            Objects.requireNonNull(taskId, "taskId");
            Objects.requireNonNull(itemId, "itemId");
            if (dispatchNo < 1) {
                throw new IllegalArgumentException("model task dispatchNo must be positive");
            }
        }

        public ModelTask(UUID taskId, UUID itemId, int dispatchNo) {
            this(taskId, itemId, dispatchNo, null);
        }
    }

    public record ModelCompleted(UUID taskId, UUID businessRef, String state, String resultRef) {
        public ModelCompleted {
            Objects.requireNonNull(taskId, "taskId");
            Objects.requireNonNull(businessRef, "businessRef");
            requireText(state, "state");
            if (resultRef != null && resultRef.isBlank()) {
                throw new IllegalArgumentException("resultRef must not be blank");
            }
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
