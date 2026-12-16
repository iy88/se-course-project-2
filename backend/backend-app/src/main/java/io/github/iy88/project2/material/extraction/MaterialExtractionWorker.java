package io.github.iy88.project2.material.extraction;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs waiting extraction attempts in-process. The matching {@code material.extract} task is still
 * registered in the outbox so a dedicated worker can consume it; this scanner is the recovery path
 * that also works when messaging is unavailable.
 */
@Component
public class MaterialExtractionWorker {
    private static final Logger LOG = LoggerFactory.getLogger(MaterialExtractionWorker.class);
    private final int batchSize;

    private final MaterialExtractions extractions;
    private final MaterialExtractionRepository repository;
    private final Clock clock;

    public MaterialExtractionWorker(MaterialExtractions extractions, MaterialExtractionRepository repository,
            Clock clock,
            @Value("${MATERIAL_EXTRACTION_SCAN_BATCH_SIZE:4}") int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("Scan batch size must be positive.");
        }
        this.batchSize = batchSize;
        this.extractions = extractions;
        this.repository = repository;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${MATERIAL_EXTRACTION_SCAN_INTERVAL_MS:5000}")
    public void scan() {
        Instant now = clock.instant();
        List<MaterialExtractionEntity> waiting = repository.waiting(now, batchSize);
        for (MaterialExtractionEntity extraction : waiting) {
            try {
                extractions.run(extraction.materialVersionId(), extraction.attempt(), now);
            } catch (RuntimeException failure) {
                LOG.warn("Material extraction attempt could not run ({})", failure.getClass().getSimpleName());
            }
        }
    }
}
