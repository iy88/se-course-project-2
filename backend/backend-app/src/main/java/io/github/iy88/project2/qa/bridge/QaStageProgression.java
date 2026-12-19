package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationWorkContext;

/** Records monotonic generation stage progress for one claimed execution epoch. */
@FunctionalInterface
public interface QaStageProgression {
    void enter(GenerationWorkContext context, GenerationStage stage);
}
