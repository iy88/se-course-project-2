package io.github.iy88.project2.statistics;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Singleton checkpoint for the material-open read model. The cursor is opaque to this module and
 * is only advanced in the same transaction as the projected facts from that page.
 */
@Entity
@Table(name = "material_open_projection_checkpoint", schema = "public")
public class MaterialOpenCheckpointEntity {
    public static final short SINGLETON_ID = 1;

    @Id
    @Column(name = "checkpoint_id")
    private short checkpointId;

    @Column(name = "material_open_feed_cursor")
    private String materialOpenFeedCursor;

    @Column(name = "updated_at")
    private Instant updatedAt;

    protected MaterialOpenCheckpointEntity() {
    }

    public String materialOpenFeedCursor() {
        return materialOpenFeedCursor;
    }

    public void advanceCursor(String cursor, Instant now) {
        this.materialOpenFeedCursor = cursor;
        this.updatedAt = now;
    }
}
