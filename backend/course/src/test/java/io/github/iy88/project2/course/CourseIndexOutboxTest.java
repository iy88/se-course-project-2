package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.IndexMessageCodec;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CourseIndexOutboxTest {
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final OutboxStore store = mock(OutboxStore.class);
    private final CourseIndexOutbox outbox = new CourseIndexOutbox(runtime, store);
    private final UUID recoveryEpoch = UUID.randomUUID();
    private final UUID courseId = UUID.randomUUID();
    private final UUID contentId = UUID.randomUUID();
    private final UUID publishedId = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-12-13T10:00:00Z");

    @Test
    void recordsTheCanonicalCourseSearchEnvelopeAndFlatPayload() {
        open();
        when(store.persist(any())).thenReturn(UUID.randomUUID());
        var intent = new PublicationPort.Intent(candidate(), publishedId, null, null);

        outbox.recordIntent(intent, now);

        MessageIntent persisted = captured();
        var envelope = persisted.envelope();
        assertThat(envelope.kind()).isEqualTo(MessageKind.TASK);
        assertThat(envelope.schemaVersion()).isEqualTo("1");
        assertThat(envelope.producer()).isEqualTo("course");
        assertThat(envelope.sourceType()).isEqualTo("course.publication");
        assertThat(envelope.sourceId()).isEqualTo(courseId);
        assertThat(envelope.sourceVersion()).isEqualTo(3L);
        assertThat(envelope.recoveryEpoch()).isEqualTo(recoveryEpoch);
        assertThat(envelope.eventOrTaskId()).isEqualTo(contentId);
        assertThat(envelope.destination()).isEqualTo("project2.task");
        assertThat(envelope.routingKey()).isEqualTo("course.search");
        assertThat(envelope.dispatchNo()).isEqualTo(1);
        assertThat(envelope.payloadRef()).contains("\"expectedPublishedContentId\":\"" + publishedId + "\"");
        assertThat(envelope.payloadRef()).doesNotContain("candidate\":{");
        assertThat(persisted.availableAt()).isEqualTo(now);
        assertThat(persisted.dedupeDigest()).isNotBlank();
        assertThat(new IndexMessageCodec().decodeIntent(envelope)).isEqualTo(intent);
    }

    @Test
    void recordsExactCourseCleanupWithItsOwnTaskIdentity() {
        open();
        when(store.persist(any())).thenReturn(UUID.randomUUID());
        var retired = new PublicationPort.RetiredScope(candidate(), "scope-old");

        outbox.recordCleanup(retired, now);

        MessageIntent persisted = captured();
        var envelope = persisted.envelope();
        assertThat(envelope.routingKey()).isEqualTo("qa.index.cleanup");
        assertThat(envelope.sourceId()).isEqualTo(courseId);
        assertThat(envelope.schemaVersion()).isEqualTo("1");
        assertThat(envelope.destination()).isEqualTo("project2.task");
        assertThat(envelope.eventOrTaskId()).isNotEqualTo(contentId);
        assertThat(new IndexMessageCodec().decodeRetiredScope(envelope)).isEqualTo(retired);
    }

    @Test
    void requiresAnOpenRecoveryGateAndRejectsNonCourseKinds() {
        var intent = new PublicationPort.Intent(candidate(), null, null, null);
        assertThatThrownBy(() -> outbox.recordIntent(intent, now))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("DEPENDENCY_UNAVAILABLE"));
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.FENCED, recoveryEpoch, "1")));
        assertThatThrownBy(() -> outbox.recordIntent(intent, now))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("DEPENDENCY_UNAVAILABLE"));
        var material = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, courseId, contentId, 3, "d");
        assertThatThrownBy(() -> outbox.recordIntent(new PublicationPort.Intent(material, null, 1L, "f"), now))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> outbox.recordCleanup(new PublicationPort.RetiredScope(material, "s"), now))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(store);
    }

    @Test
    void skipsLegacyPublicationsWithoutPersistedDigestOrScope() {
        var legacy = new CoursePublicationEntity();
        legacy.courseId = courseId;
        legacy.contentId = contentId;
        legacy.publicationEpoch = 3;
        assertThat(outbox.recordPublishedCleanup(legacy, now)).isFalse();
        legacy.inputDigest = "sha256:old";
        assertThat(outbox.recordPublishedCleanup(legacy, now)).isFalse();
        legacy.indexScope = "scope-old";
        open();
        when(store.persist(any())).thenReturn(UUID.randomUUID());
        assertThat(outbox.recordPublishedCleanup(legacy, now)).isTrue();
        verify(store).persist(any());
    }

    private void open() {
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.OPEN, recoveryEpoch, "1")));
    }

    private PublicationPort.Candidate candidate() {
        return new PublicationPort.Candidate(PublicationPort.Kind.COURSE, courseId, contentId, 3, "sha256:input");
    }

    private MessageIntent captured() {
        ArgumentCaptor<MessageIntent> captor = ArgumentCaptor.forClass(MessageIntent.class);
        verify(store).persist(captor.capture());
        return captor.getValue();
    }
}
