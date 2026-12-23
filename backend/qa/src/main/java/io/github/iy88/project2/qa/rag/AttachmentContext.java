package io.github.iy88.project2.qa.rag;

import java.util.ArrayList;
import java.util.List;

/** Versioned attachment context, separated internally from the current user's own message. */
public record AttachmentContext(int version, List<Entry> entries, List<Notice> notices) {
    public static final int CURRENT_VERSION = 1;

    public enum Provenance {
        CURRENT_USER,
        HISTORY
    }

    public record Entry(Provenance provenance, String filename, String mediaType, String text,
            List<Integer> imageNumbers) {
        public Entry {
            if (provenance == null) {
                throw new IllegalArgumentException("An attachment entry requires its provenance");
            }
            filename = filename == null ? "" : filename;
            mediaType = mediaType == null ? "" : mediaType;
            text = text == null ? "" : text;
            imageNumbers = copyImages(imageNumbers);
        }
    }

    public record Notice(Kind kind, String filename, String reason) {
        public enum Kind {
            ATTACHMENT,
            EVIDENCE,
            MEDIA
        }

        public Notice {
            if (kind == null) {
                throw new IllegalArgumentException("A missing-media notice requires its kind");
            }
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("A missing-media notice requires a reason");
            }
            filename = filename == null || filename.isBlank() ? null : filename;
        }
    }

    public AttachmentContext {
        if (version < 1) {
            throw new IllegalArgumentException("An attachment context version must be positive");
        }
        entries = entries == null ? List.of() : List.copyOf(entries);
        notices = notices == null ? List.of() : List.copyOf(notices);
    }

    public static AttachmentContext empty() {
        return new AttachmentContext(CURRENT_VERSION, List.of(), List.of());
    }

    private static List<Integer> copyImages(List<Integer> imageNumbers) {
        if (imageNumbers == null || imageNumbers.isEmpty()) {
            return List.of();
        }
        List<Integer> copy = new ArrayList<>(imageNumbers.size());
        for (Integer number : imageNumbers) {
            if (number == null || number < 1) {
                throw new IllegalArgumentException("Image numbers start at one");
            }
            copy.add(number);
        }
        return List.copyOf(copy);
    }
}
