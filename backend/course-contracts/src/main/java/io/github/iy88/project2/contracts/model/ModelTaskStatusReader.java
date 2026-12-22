package io.github.iy88.project2.contracts.model;

import java.util.Optional;
import java.util.UUID;

/** Internal progress read boundary implemented by the model task module (G). */
public interface ModelTaskStatusReader {
    Optional<ModelTaskStatus> getStatus(UUID taskId);
}
