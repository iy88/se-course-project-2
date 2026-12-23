package io.github.iy88.project2.qa.rag;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Versioned course-material context; entries are numbered exactly as sent evidence. */
public record RagContext(int version, List<Entry> entries) {
    public static final int CURRENT_VERSION = 1;

    public record Entry(int number, String title, String locator, String text,
            List<Integer> imageNumbers) {
        public Entry {
            if (number < 1) {
                throw new IllegalArgumentException("Evidence numbers start at one");
            }
            title = title == null ? "" : title;
            locator = locator == null ? "" : locator;
            text = text == null ? "" : text;
            imageNumbers = copyImages(imageNumbers);
        }
    }

    public RagContext {
        if (version < 1) {
            throw new IllegalArgumentException("A RAG context version must be positive");
        }
        entries = entries == null ? List.of() : List.copyOf(entries);
        for (int index = 0; index < entries.size(); index++) {
            if (entries.get(index).number() != index + 1) {
                throw new IllegalArgumentException("Evidence numbers must be sequential from one");
            }
        }
    }

    public static RagContext empty() {
        return new RagContext(CURRENT_VERSION, List.of());
    }

    public static RagContext from(List<RagEvidence> sentEvidence,
            Map<String, List<Integer>> imageNumbersByEvidence) {
        List<RagEvidence> evidence = sentEvidence == null ? List.of() : List.copyOf(sentEvidence);
        Objects.requireNonNull(imageNumbersByEvidence, "imageNumbersByEvidence");
        List<Entry> entries = new ArrayList<>(evidence.size());
        for (int index = 0; index < evidence.size(); index++) {
            RagEvidence item = evidence.get(index);
            if (item == null) {
                throw new IllegalArgumentException("Sent evidence must not be null");
            }
            String locator = item.locator() == null || item.locator().unitRef() == null ? ""
                    : item.locator().unitRef();
            entries.add(new Entry(index + 1, item.title(), locator, item.text(),
                    imageNumbersByEvidence.getOrDefault(item.evidenceId(), List.of())));
        }
        return new RagContext(CURRENT_VERSION, entries);
    }

    public int evidenceCount() {
        return entries.size();
    }

    public List<Integer> allowedCitationNumbers() {
        return entries.stream().map(Entry::number).toList();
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
