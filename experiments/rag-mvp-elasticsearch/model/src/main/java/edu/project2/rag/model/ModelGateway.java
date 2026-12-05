package edu.project2.rag.model;

import java.util.List;
import java.util.function.Consumer;

public interface ModelGateway {
    int DIMENSIONS = 1024;
    int EMBEDDING_BATCH_SIZE = 10;

    List<float[]> embed(List<String> texts, boolean query);

    List<RankedIndex> rerank(String query, List<String> documents);

    void streamAnswer(String systemPrompt, String userPrompt, List<ImageInput> images,
            Consumer<String> onThinking, Consumer<String> onText);

    record RankedIndex(int index, double score) {}

    record ImageInput(String sourceLabel, String mediaType, byte[] bytes) {}
}
