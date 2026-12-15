package io.github.iy88.project2.material.access;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "material_open_feed_head", schema = "public")
public class MaterialOpenFeedHeadEntity {
    @Id
    private short id;

    @Column(name = "last_seq")
    private long lastSeq;

    protected MaterialOpenFeedHeadEntity() { }

    public short id() {
        return id;
    }

    public long lastSeq() {
        return lastSeq;
    }

    public long nextSeq() {
        lastSeq++;
        return lastSeq;
    }
}
