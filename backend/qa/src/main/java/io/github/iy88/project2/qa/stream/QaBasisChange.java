package io.github.iy88.project2.qa.stream;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Compares the previous complete selected answer basis with this turn's sent evidence basis. */
public record QaBasisChange(boolean basisChanged, List<UUID> addedVersionIds,
        List<UUID> removedVersionIds, List<ReplacedBasis> replaced,
        List<UUID> unchangedVersionIds) {
    public QaBasisChange {
        addedVersionIds = List.copyOf(addedVersionIds == null ? List.of() : addedVersionIds);
        removedVersionIds = List.copyOf(removedVersionIds == null ? List.of() : removedVersionIds);
        replaced = List.copyOf(replaced == null ? List.of() : replaced);
        unchangedVersionIds = List.copyOf(unchangedVersionIds == null ? List.of()
                : unchangedVersionIds);
    }

    public record ReplacedBasis(UUID materialId, UUID previousVersionId, UUID currentVersionId) { }

    public static QaBasisChange compare(List<QaBasisEntry> previous, List<QaBasisEntry> current) {
        Map<UUID, QaBasisEntry> previousByVersion = index(previous);
        Map<UUID, QaBasisEntry> currentByVersion = index(current);
        List<UUID> added = new ArrayList<>();
        List<UUID> unchanged = new ArrayList<>();
        for (Map.Entry<UUID, QaBasisEntry> entry : currentByVersion.entrySet()) {
            if (previousByVersion.containsKey(entry.getKey())) {
                unchanged.add(entry.getKey());
            } else {
                added.add(entry.getKey());
            }
        }
        List<UUID> removed = new ArrayList<>();
        for (UUID versionId : previousByVersion.keySet()) {
            if (!currentByVersion.containsKey(versionId)) {
                removed.add(versionId);
            }
        }
        List<ReplacedBasis> replaced = replaced(previousByVersion, currentByVersion, removed, added);
        return new QaBasisChange(!added.isEmpty() || !removed.isEmpty(), added, removed, replaced,
                unchanged);
    }

    private static Map<UUID, QaBasisEntry> index(List<QaBasisEntry> entries) {
        Map<UUID, QaBasisEntry> indexed = new LinkedHashMap<>();
        if (entries == null) {
            return indexed;
        }
        for (QaBasisEntry entry : entries) {
            if (entry == null) {
                continue;
            }
            QaBasisEntry existing = indexed.get(entry.materialVersionId());
            if (existing == null || (existing.materialId() == null && entry.materialId() != null)) {
                indexed.put(entry.materialVersionId(), entry);
            }
        }
        return indexed;
    }

    private static List<ReplacedBasis> replaced(Map<UUID, QaBasisEntry> previous,
            Map<UUID, QaBasisEntry> current, List<UUID> removed, List<UUID> added) {
        List<ReplacedBasis> replaced = new ArrayList<>();
        List<UUID> availableAdded = new ArrayList<>(added);
        for (UUID previousVersion : removed) {
            QaBasisEntry old = previous.get(previousVersion);
            if (old == null || old.materialId() == null) {
                continue;
            }
            UUID replacement = findReplacement(old.materialId(), availableAdded, current);
            if (replacement != null) {
                availableAdded.remove(replacement);
                replaced.add(new ReplacedBasis(old.materialId(), previousVersion, replacement));
            }
        }
        return replaced;
    }

    private static UUID findReplacement(UUID materialId, List<UUID> availableAdded,
            Map<UUID, QaBasisEntry> current) {
        for (UUID candidate : availableAdded) {
            QaBasisEntry entry = current.get(candidate);
            if (entry != null && materialId.equals(entry.materialId())) {
                return candidate;
            }
        }
        return null;
    }
}
