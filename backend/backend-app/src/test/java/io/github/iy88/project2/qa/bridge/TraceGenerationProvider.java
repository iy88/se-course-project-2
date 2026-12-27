package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

final class TraceGenerationProvider implements GenerationProvider {
    private final List<String> events;
    RerankRequest rerankRequest;
    RerankResult rerankReply;
    GenerationRequest generationRequest;
    GenerationResult generationReply;
    List<GenerationDelta> deltas = List.of();
    CallFailure streamFailure;
    Runnable onStream = () -> { };
    int streamCalls;

    TraceGenerationProvider(List<String> events) {
        this.events = events;
    }

    @Override
    public String provider() {
        return "dashscope";
    }

    @Override
    public ProviderCapabilities capabilities() {
        return new ProviderCapabilities(Set.of("general-model"), Set.of("general-model"));
    }

    @Override
    public GenerationResult stream(GenerationRequest request, Consumer<GenerationDelta> onDelta) {
        streamCalls++;
        events.add("provider.stream");
        generationRequest = request;
        onStream.run();
        for (GenerationDelta delta : deltas) {
            onDelta.accept(delta);
        }
        if (streamFailure != null) {
            throw streamFailure;
        }
        return generationReply;
    }

    @Override
    public RerankResult rerank(RerankRequest request) {
        events.add("provider.rerank");
        rerankRequest = request;
        return rerankReply;
    }
}
