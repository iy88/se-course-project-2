package io.github.iy88.project2.contracts.course;

import java.util.List;

/** Shared bounded document image extraction contract for materials and QA attachments. */
public interface ContentImageExtractor {
    record ExtractedImage(String unitType, String unitRef, int imageOrdinal, String mediaType, byte[] content,
            String checksum) {
        public ExtractedImage {
            content = content == null ? new byte[0] : content.clone();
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

        public static Result empty() {
            return new Result(List.of());
        }
    }

    Result extract(String fileName, String mediaType, byte[] content);
}
