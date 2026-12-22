package io.github.iy88.project2.material.extraction;

import io.github.iy88.project2.contracts.course.ContentExtractionException;
import io.github.iy88.project2.contracts.course.ContentTextExtractor;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** Exposes the material text extractor through the shared content extraction contract. */
@Component
public class MaterialContentTextExtractorAdapter implements ContentTextExtractor {
    private final MaterialTextExtractor delegate;

    public MaterialContentTextExtractorAdapter(MaterialTextExtractor delegate) {
        this.delegate = delegate;
    }

    @Override
    public Result extract(String fileName, String mediaType, byte[] content) {
        try {
            MaterialTextExtractor.Result result = delegate.extract(fileName, mediaType, content);
            List<Unit> units = new ArrayList<>(result.units().size());
            for (MaterialTextExtractor.Unit unit : result.units()) {
                units.add(new Unit(unit.unitType(), unit.unitRef(), unit.text()));
            }
            return new Result(result.extractorName(), result.extractorVersion(), units);
        } catch (PermanentExtractionException permanent) {
            throw new ContentExtractionException(permanent.getMessage(), false, permanent);
        } catch (RuntimeException transientFailure) {
            throw new ContentExtractionException("Text extraction failed.", true, transientFailure);
        }
    }
}
