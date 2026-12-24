package io.github.iy88.project2.material.extraction;

import io.github.iy88.project2.contracts.course.ContentImageExtractor;
import io.github.iy88.project2.contracts.course.ContentExtractionException;
import java.util.Objects;
import org.springframework.stereotype.Component;

/** Exposes the material image extractor through the shared image extraction contract. */
@Component
public class MaterialContentImageExtractorAdapter implements ContentImageExtractor {
    private final MaterialImageExtractor delegate;

    public MaterialContentImageExtractorAdapter(MaterialImageExtractor delegate) {
        this.delegate = delegate;
    }

    @Override
    public Result extract(String fileName, String mediaType, byte[] content) {
        MaterialImageExtractor.Result source;
        try {
            source = delegate.extract(fileName, mediaType, content);
        } catch (PermanentExtractionException permanent) {
            throw new ContentExtractionException(permanent.getMessage(), false, permanent);
        }
        if (source == null || source.images().isEmpty()) {
            return Result.empty();
        }
        return new Result(source.images().stream()
                .filter(Objects::nonNull)
                .map(image -> new ExtractedImage(image.unitType(), image.unitRef(), image.imageOrdinal(),
                        image.mediaType(), image.content(), image.checksum()))
                .toList());
    }
}
