package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

final class RagMediaBinding {
    private RagMediaBinding() {
    }

    record Binding(List<RagEvidence> evidence, List<QaMediaPort.MissingMedia> addedMissing) { }

    static Binding bind(List<RagEvidence> selected,
            List<QaMediaPort.InlineMedia> images, List<QaMediaPort.MissingMedia> missing) {
        Set<String> missingEvidenceIds = new HashSet<>();
        for (QaMediaPort.MissingMedia item : missing) {
            if (item != null && item.evidenceId() != null) {
                missingEvidenceIds.add(item.evidenceId());
            }
        }
        List<RagEvidence> kept = new ArrayList<>();
        List<QaMediaPort.MissingMedia> addedMissing = new ArrayList<>();
        for (RagEvidence evidence : selected) {
            List<EvidenceSearchPort.MediaRef> refs = sentMediaRefs(evidence, images);
            boolean missingReferencedMedia = !evidence.mediaRefs().isEmpty() && refs.isEmpty();
            if (missingEvidenceIds.contains(evidence.evidenceId()) || missingReferencedMedia) {
                if (missingReferencedMedia && !missingEvidenceIds.contains(evidence.evidenceId())) {
                    addedMissing.add(new QaMediaPort.MissingMedia(null, evidence.evidenceId(),
                            evidence.mediaRefs().getFirst().mediaId(),
                            "EVIDENCE_MEDIA_UNAVAILABLE"));
                }
                continue;
            }
            int rank = kept.size() + 1;
            kept.add(new RagEvidence(evidence.evidenceId(), evidence.materialId(),
                    evidence.materialVersionId(), evidence.materialFileId(), evidence.chunkKey(),
                    evidence.scopeKey(), evidence.modelGeneration(), evidence.publicationEpoch(),
                    evidence.sourceRevision(), evidence.locator(), evidence.text(), refs, rank,
                    evidence.title(), evidence.sources()));
        }
        return new Binding(List.copyOf(kept), List.copyOf(addedMissing));
    }

    private static List<EvidenceSearchPort.MediaRef> sentMediaRefs(RagEvidence evidence,
            List<QaMediaPort.InlineMedia> sentImages) {
        List<EvidenceSearchPort.MediaRef> refs = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (EvidenceSearchPort.MediaRef ref : evidence.mediaRefs()) {
            if (isSentImage(ref, sentImages)) {
                addRef(refs, seen, ref);
            }
        }
        addSentImageRefs(evidence, sentImages, refs, seen);
        return List.copyOf(refs);
    }

    static Map<String, List<Integer>> evidenceImageNumbers(List<RagEvidence> evidence,
            List<QaMediaPort.InlineMedia> images, int offset) {
        Map<String, List<Integer>> numbers = new LinkedHashMap<>();
        for (RagEvidence item : evidence) {
            List<Integer> itemNumbers = new ArrayList<>();
            for (int index = 0; index < images.size(); index++) {
                if (matchesEvidenceLocator(images.get(index), item)) {
                    itemNumbers.add(offset + index + 1);
                }
            }
            numbers.put(item.evidenceId(), List.copyOf(itemNumbers));
        }
        return numbers;
    }

    private static boolean isSentImage(EvidenceSearchPort.MediaRef ref,
            List<QaMediaPort.InlineMedia> sentImages) {
        for (QaMediaPort.InlineMedia image : sentImages) {
            if (image.imageId().equals(ref.mediaId())
                    || Objects.equals(image.materialVersionId(), ref.materialVersionId())
                    && Objects.equals(image.materialFileId(), ref.materialFileId())
                    && locatorMatches(image.locator(), ref.locator())) {
                return true;
            }
        }
        return false;
    }

    private static void addSentImageRefs(RagEvidence evidence,
            List<QaMediaPort.InlineMedia> sentImages, List<EvidenceSearchPort.MediaRef> refs,
            Set<String> seen) {
        for (QaMediaPort.InlineMedia image : sentImages) {
            if (!matchesEvidenceLocator(image, evidence)) {
                continue;
            }
            EvidenceSearchPort.Locator locator = new EvidenceSearchPort.Locator(
                    evidence.locator().unitRef(), evidence.locator().start(), evidence.locator().end());
            addRef(refs, seen, new EvidenceSearchPort.MediaRef(
                    image.materialId() == null ? evidence.materialId() : image.materialId(),
                    image.materialVersionId(), image.materialFileId(), image.imageId(),
                    image.mediaType(), locator));
        }
    }

    private static boolean matchesEvidenceLocator(QaMediaPort.InlineMedia image, RagEvidence evidence) {
        if (!Objects.equals(image.materialVersionId(), evidence.materialVersionId())) {
            return false;
        }
        if (image.materialFileId() != null && evidence.materialFileId() != null
                && !Objects.equals(image.materialFileId(), evidence.materialFileId())) {
            return false;
        }
        return locatorMatches(image.locator(), new EvidenceSearchPort.Locator(
                evidence.locator().unitRef(), evidence.locator().start(), evidence.locator().end()));
    }

    private static boolean locatorMatches(String imageLocator, EvidenceSearchPort.Locator locator) {
        if (imageLocator == null || imageLocator.isBlank() || locator == null
                || locator.unitRef() == null || locator.unitRef().isBlank()) {
            return true;
        }
        return imageLocator.equals(locator.unitRef());
    }

    private static void addRef(List<EvidenceSearchPort.MediaRef> refs, Set<String> seen,
            EvidenceSearchPort.MediaRef ref) {
        if (seen.add(ref.mediaId().toString())) {
            refs.add(ref);
        }
    }

}
