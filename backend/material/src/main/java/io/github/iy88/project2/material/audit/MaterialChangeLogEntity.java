package io.github.iy88.project2.material.audit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "material_change_log", schema = "public")
public class MaterialChangeLogEntity {
    @Id
    private UUID id;

    @Column(name = "material_id")
    private UUID materialId;

    @Enumerated(EnumType.STRING)
    @Column(name = "change_type")
    private MaterialChangeType changeType;

    @Column(name = "actor_id")
    private UUID actorId;

    @Column(name = "actor_role")
    private String actorRole;

    @Column(name = "before_value")
    private String beforeValue;

    @Column(name = "after_value")
    private String afterValue;

    private String reason;

    @Column(name = "occurred_at")
    private Instant occurredAt;

    protected MaterialChangeLogEntity() { }

    public MaterialChangeLogEntity(UUID id, UUID materialId, MaterialChangeType changeType, UUID actorId,
            String actorRole, String beforeValue, String afterValue, String reason, Instant now) {
        this.id = id;
        this.materialId = materialId;
        this.changeType = changeType;
        this.actorId = actorId;
        this.actorRole = actorRole;
        this.beforeValue = beforeValue;
        this.afterValue = afterValue;
        this.reason = reason;
        this.occurredAt = now;
    }

    public UUID id() {
        return id;
    }

    public MaterialChangeType changeType() {
        return changeType;
    }

    public String beforeValue() {
        return beforeValue;
    }

    public String afterValue() {
        return afterValue;
    }

    public String reason() {
        return reason;
    }
}
