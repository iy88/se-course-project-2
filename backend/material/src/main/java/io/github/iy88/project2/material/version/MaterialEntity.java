package io.github.iy88.project2.material.version;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "material", schema = "public")
public class MaterialEntity {
    @Id
    private UUID id;

    private String name;

    @Column(name = "current_maintainer_id")
    private UUID currentMaintainerId;

    @Column(name = "restrict_new_binding")
    private boolean restrictNewBinding;

    @Column(name = "created_by")
    private UUID createdBy;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "row_version")
    private long rowVersion;

    @Column(name = "source_revision")
    private long sourceRevision;

    protected MaterialEntity() { }

    public MaterialEntity(UUID id, String name, UUID maintainerId, Instant now) {
        this.id = id;
        this.name = name;
        this.currentMaintainerId = maintainerId;
        this.createdBy = maintainerId;
        this.createdAt = now;
        this.rowVersion = 1;
        this.sourceRevision = 0;
    }

    public UUID id() {
        return id;
    }

    public String name() {
        return name;
    }

    public UUID currentMaintainerId() {
        return currentMaintainerId;
    }

    public boolean restrictNewBinding() {
        return restrictNewBinding;
    }

    public UUID createdBy() {
        return createdBy;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public long rowVersion() {
        return rowVersion;
    }

    public long sourceRevision() {
        return sourceRevision;
    }

    public void changeMaintainer(UUID maintainerId) {
        currentMaintainerId = maintainerId;
        rowVersion++;
    }

    public void restrict(boolean restrict) {
        restrictNewBinding = restrict;
        rowVersion++;
    }

    public void advanceSourceRevision() {
        sourceRevision++;
    }
}
