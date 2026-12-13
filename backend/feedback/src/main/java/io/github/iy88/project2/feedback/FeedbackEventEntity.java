package io.github.iy88.project2.feedback;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Append-only processing history entry, including the disputes raised by the submitter. */
@Entity
@Table(name = "feedback_event", schema = "public")
class FeedbackEventEntity {
    enum Kind {
        SUBMITTED,
        ACCEPTED,
        CONCLUDED,
        DISPUTED,
        TRANSFER_REQUESTED,
        TRANSFER_CLOSED,
        ASSIGNED
    }

    @Id
    private UUID eventId;

    @Column(name = "feedback_id")
    private UUID feedbackId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type")
    private Kind kind;

    @Column(name = "actor_id")
    private UUID actorId;

    @Column(name = "actor_name")
    private String actorName;

    @Column(name = "actor_role")
    private String actorRole;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_stage")
    private FeedbackStage fromStage;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_stage")
    private FeedbackStage toStage;

    @Column(name = "event_note")
    private String eventNote;

    @Column(name = "event_revision")
    private long eventRevision;

    @Column(name = "occurred_at")
    private Instant occurredAt;

    protected FeedbackEventEntity() {
    }

    static FeedbackEventEntity record(UUID feedbackId, Kind kind, FeedbackViews.FeedbackAssignee actor,
            FeedbackStage fromStage, FeedbackStage toStage, String note, long revision, Instant now) {
        FeedbackEventEntity event = new FeedbackEventEntity();
        event.eventId = UUID.randomUUID();
        event.feedbackId = feedbackId;
        event.kind = kind;
        event.actorId = actor.id();
        event.actorName = actor.name();
        event.actorRole = actor.role();
        event.fromStage = fromStage;
        event.toStage = toStage;
        event.eventNote = note;
        event.eventRevision = revision;
        event.occurredAt = now;
        return event;
    }

    Kind kind() {
        return kind;
    }

    String eventNote() {
        return eventNote;
    }

    FeedbackViews.FeedbackDispute dispute() {
        return new FeedbackViews.FeedbackDispute(eventNote, occurredAt);
    }
}
