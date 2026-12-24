package io.github.iy88.project2.semantic.async;

import io.github.iy88.project2.contracts.semantic.SemanticTopology;

public enum SemanticTaskType {
    VECTOR(SemanticTopology.VECTOR),
    NETWORK(SemanticTopology.NETWORK),
    PERSONAL(SemanticTopology.PERSONAL),
    CORPUS(SemanticTopology.CORPUS);

    private final String route;

    SemanticTaskType(String route) {
        this.route = route;
    }

    public String route() {
        return route;
    }
}
