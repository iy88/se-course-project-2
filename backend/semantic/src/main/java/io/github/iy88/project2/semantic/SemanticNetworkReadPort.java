package io.github.iy88.project2.semantic;

import java.util.UUID;

public interface SemanticNetworkReadPort {
    SemanticViews.Graph graph(UUID account, SemanticViews.Scope scope, UUID projection, String cursor, int limit);
    SemanticViews.NodePage search(UUID account, String query, UUID course, String cursor, int limit);
}
