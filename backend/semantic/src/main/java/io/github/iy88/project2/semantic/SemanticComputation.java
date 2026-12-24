package io.github.iy88.project2.semantic;

import io.github.iy88.project2.semantic.async.PreparedPage;
import io.github.iy88.project2.semantic.async.SemanticPageCalculator;
import io.github.iy88.project2.semantic.async.SemanticTaskType;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
record SemanticComputation(VectorProjection vectors, NetworkProjection network, PersonalProjection personal,
        LearnerRefresh learners) implements SemanticPageCalculator {
    @Override
    public PreparedPage prepare(SemanticTaskType type, String key, String generation, Long revision,
            UUID batch, String checkpoint, int pageAttempt) {
        return switch (type) {
            case VECTOR -> vectors.prepare(key, checkpoint);
            case NETWORK -> network.prepare(generation, revision, batch, checkpoint, pageAttempt);
            case PERSONAL -> personal.prepare(UUID.fromString(key), checkpoint);
            case CORPUS -> learners.prepare(generation, revision, batch, checkpoint);
        };
    }
}
