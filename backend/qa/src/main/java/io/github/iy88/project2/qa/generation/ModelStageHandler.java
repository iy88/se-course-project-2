package io.github.iy88.project2.qa.generation;

/** Handles one QA model stage task or its completion receipt outside messaging concerns. */
public interface ModelStageHandler {
    void processModel(String route, GenerationPayloads.ModelTask task);

    void processCompleted(GenerationPayloads.ModelCompleted completed);
}
