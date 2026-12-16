package io.github.iy88.project2.material.admin;

import io.github.iy88.project2.material.audit.MaterialChangeLogEntity;
import io.github.iy88.project2.material.audit.MaterialChangeLogRepository;
import io.github.iy88.project2.material.audit.MaterialChangeType;
import io.github.iy88.project2.material.kernel.MaterialAccounts;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialViews;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialRepository;

import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Administrator-only material governance: maintainer handover and binding restriction. */
@Service
public class MaterialAdmin {
    private final MaterialRepository materials;
    private final MaterialChangeLogRepository changes;
    private final MaterialAccounts accounts;

    public MaterialAdmin(MaterialRepository materials, MaterialChangeLogRepository changes,
            MaterialAccounts accounts) {
        this.materials = materials;
        this.changes = changes;
        this.accounts = accounts;
    }

    @Transactional
    public MaterialViews.Maintainer changeMaintainer(UUID adminId, UUID materialId, UUID accountId, String reason,
            Instant now) {
        MaterialEntity material = materials.require(materialId, true);
        if (!accounts.eligibleMaintainer(accountId)) {
            throw MaterialFailure.conflict("MAINTAINER_INELIGIBLE",
                    "The account cannot maintain materials.");
        }
        String before = material.currentMaintainerId().toString();
        if (!material.currentMaintainerId().equals(accountId)) {
            material.changeMaintainer(accountId);
            changes.persist(new MaterialChangeLogEntity(UUID.randomUUID(), material.id(),
                    MaterialChangeType.MAINTAINER_CHANGED, adminId, "ADMIN", before, accountId.toString(), reason, now));
        }
        return new MaterialViews.Maintainer(material.id(), accounts.summary(accountId));
    }

    @Transactional
    public MaterialViews.Restriction restrict(UUID adminId, UUID materialId, boolean restrictNewBinding,
            Instant now) {
        MaterialEntity material = materials.require(materialId, true);
        boolean before = material.restrictNewBinding();
        if (before != restrictNewBinding) {
            material.restrict(restrictNewBinding);
            changes.persist(new MaterialChangeLogEntity(UUID.randomUUID(), material.id(),
                    restrictNewBinding ? MaterialChangeType.RESTRICTION_ENABLED
                            : MaterialChangeType.RESTRICTION_DISABLED,
                    adminId, "ADMIN", Boolean.toString(before), Boolean.toString(restrictNewBinding), null, now));
        }
        return new MaterialViews.Restriction(material.id(), material.restrictNewBinding());
    }
}
