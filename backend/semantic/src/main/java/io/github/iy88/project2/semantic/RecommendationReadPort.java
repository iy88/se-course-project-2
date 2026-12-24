package io.github.iy88.project2.semantic;

import java.util.UUID;

public interface RecommendationReadPort {
    SemanticViews.Recommendations read(UUID account, int limit);
}
