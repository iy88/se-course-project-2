package io.github.iy88.project2.postgresql;

import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState.GateState;

import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "async_runtime_state", schema = "public")
public class AsyncRuntimeStateEntity {
    @Id
    private boolean singleton;

    @Enumerated(EnumType.STRING)
    @Column(name = "gate_state")
    private GateState gateState;

    @Column(name = "recovery_epoch")
    private UUID recoveryEpoch;

    @Column(name = "topology_version")
    private String topologyVersion;

    @Column(name = "recovery_record_ref")
    private String recoveryRecordRef;

    protected AsyncRuntimeStateEntity() {
    }

    public GateState gateState() {
        return gateState;
    }

    public UUID recoveryEpoch() {
        return recoveryEpoch;
    }

    public String topologyVersion() {
        return topologyVersion;
    }
}
