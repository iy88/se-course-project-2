package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.qa.QaPorts;
import java.util.List;
import java.util.UUID;

/**
 * Public seam for reading the immutable content of the current path checked by the QA session
 * slice. The session slice validates ownership, deletion and branch state; callers never read
 * session or answer tables directly.
 */
@FunctionalInterface
public interface PathContextReader {
    QaPorts.FrozenPath readCurrentPath(UUID sessionId, List<QaPorts.MessageRef> orderedPath);
}
