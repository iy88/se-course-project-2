package io.github.iy88.project2.qa.stream;

import java.util.List;
import java.util.UUID;

/** Reads the persisted actual model-input basis for a completed answer version. */
public interface QaAnswerBasisReader {
    List<QaBasisEntry> readAnswerBasis(UUID answerVersionId);
}
