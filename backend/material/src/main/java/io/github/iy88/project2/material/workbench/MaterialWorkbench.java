package io.github.iy88.project2.material.workbench;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.kernel.MaterialViews;
import io.github.iy88.project2.material.kernel.PageQuery;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Authoring workbench, administrator review queue and draft material picker projections. */
@Service
public class MaterialWorkbench {
    private final MaterialVersionRepository versions;
    private final MaterialFileRepository files;
    private final ObjectProvider<CoursePorts> courses;

    public MaterialWorkbench(MaterialVersionRepository versions, MaterialFileRepository files,
            ObjectProvider<CoursePorts> courses) {
        this.versions = versions;
        this.files = files;
        this.courses = courses;
    }

    @Transactional(readOnly = true)
    public MaterialViews.WorkbenchPage listManaged(UUID actorId, boolean admin, String keyword,
            MaterialVersionStatus status, PageQuery page) {
        List<Object[]> rows = versions.latestManaged(actorId, admin, keyword, status, page);
        long total = versions.countManaged(actorId, admin, keyword, status);
        List<UUID> materialIds = new ArrayList<>();
        for (Object[] row : rows) {
            materialIds.add(((MaterialEntity) row[1]).id());
        }
        Map<UUID, MaterialVersionEntity> active = new HashMap<>();
        for (MaterialVersionEntity available : versions.availableByMaterialIds(materialIds)) {
            active.put(available.materialId(), available);
        }
        List<MaterialViews.WorkbenchRow> items = new ArrayList<>();
        for (Object[] row : rows) {
            MaterialVersionEntity version = (MaterialVersionEntity) row[0];
            MaterialEntity material = (MaterialEntity) row[1];
            MaterialVersionEntity activeVersion = active.get(material.id());
            items.add(new MaterialViews.WorkbenchRow(material.id(), material.name(), version.id(), version.status(),
                    activeVersion == null ? null : activeVersion.id(),
                    activeVersion == null ? null : activeVersion.versionNo(), updatedAt(version)));
        }
        return new MaterialViews.WorkbenchPage(items, total, page.page(), page.size());
    }

    @Transactional(readOnly = true)
    public MaterialViews.WorkbenchPage reviewQueue(String keyword, MaterialVersionStatus status, PageQuery page) {
        List<Object[]> rows = versions.reviewQueue(keyword, status, page);
        long total = versions.countReviewQueue(keyword, status);
        List<UUID> materialIds = new ArrayList<>();
        for (Object[] row : rows) {
            materialIds.add(((MaterialEntity) row[1]).id());
        }
        Map<UUID, MaterialVersionEntity> active = new HashMap<>();
        for (MaterialVersionEntity available : versions.availableByMaterialIds(materialIds)) {
            active.put(available.materialId(), available);
        }
        List<MaterialViews.WorkbenchRow> items = new ArrayList<>();
        for (Object[] row : rows) {
            MaterialVersionEntity version = (MaterialVersionEntity) row[0];
            MaterialEntity material = (MaterialEntity) row[1];
            MaterialVersionEntity activeVersion = active.get(material.id());
            items.add(new MaterialViews.WorkbenchRow(material.id(), material.name(), version.id(), version.status(),
                    activeVersion == null ? null : activeVersion.id(),
                    activeVersion == null ? null : activeVersion.versionNo(), updatedAt(version)));
        }
        return new MaterialViews.WorkbenchPage(items, total, page.page(), page.size());
    }

    /**
     * Returns confirmed logical files only after the course slice has verified the current editor and
     * draft revision. Physical versions, object keys and signatures never appear here.
     */
    @Transactional(readOnly = true)
    public MaterialViews.PickerPage picker(UUID actorId, boolean admin, UUID courseId, UUID contentId,
            long draftRevision, String keyword, PageQuery page) {
        CoursePorts ports = courses.getIfAvailable();
        if (ports == null) {
            throw MaterialFailure.unavailable("Course authoring is temporarily unavailable.");
        }
        ports.requireDraftAccess(new CoursePorts.Subject(actorId),
                new CoursePorts.DraftAccessContext(courseId, contentId, draftRevision));
        List<Object[]> rows = files.picker(actorId, admin, keyword, page.offset(), page.size());
        long total = files.countPicker(actorId, admin, keyword);
        List<MaterialViews.PickerRow> items = new ArrayList<>();
        for (Object[] row : rows) {
            MaterialFileEntity file = (MaterialFileEntity) row[0];
            MaterialEntity material = (MaterialEntity) row[1];
            items.add(new MaterialViews.PickerRow(material.id(), material.id(), file.fileName(), file.mediaType()));
        }
        return new MaterialViews.PickerPage(items, total, page.page(), page.size());
    }

    private static Instant updatedAt(MaterialVersionEntity version) {
        if (version.effectiveAt() != null) {
            return version.effectiveAt();
        }
        return version.submittedAt() != null ? version.submittedAt() : version.createdAt();
    }
}
