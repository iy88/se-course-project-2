package io.github.iy88.project2.material.extraction;

import java.util.List;

/** Extracts bounded document images for one confirmed material file. */
public interface MaterialImageExtractor {
    record ExtractedImage(String unitType, String unitRef, int imageOrdinal, String mediaType, byte[] content,
            String checksum) {
        public ExtractedImage {
            if (content == null) {
                content = new byte[0];
            }
            content = content.clone();
        }

        @Override
        public byte[] content() {
            return content.clone();
        }
    }

    record Result(List<ExtractedImage> images) {
        public Result {
            images = images == null ? List.of() : List.copyOf(images);
        }
    }

    Result extract(String fileName, String mediaType, byte[] content);
}
