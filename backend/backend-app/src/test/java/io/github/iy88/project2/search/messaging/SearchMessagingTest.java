package io.github.iy88.project2.search.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;

class SearchMessagingTest {
    private final UUID epoch = UUID.randomUUID();
    private final UUID subject = UUID.randomUUID();
    private final UUID version = UUID.randomUUID();
    private final PublicationPort publications = mock(PublicationPort.class);
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final MockEnvironment env = new MockEnvironment().withProperty("RABBITMQ_HOST", "127.0.0.1")
            .withProperty("RABBITMQ_PORT", "5672").withProperty("RABBITMQ_VHOST", "local-test")
            .withProperty("RABBITMQ_CONSUMER_USERNAME", "consumer").withProperty("RABBITMQ_CONSUMER_PASSWORD", "test");

    @Test
    void transportAndRecoveryGuardsRejectOrDeferBeforeRegistration() {
        var config = new SearchMessagingConfiguration();
        try (var consumer = config.searchMessaging(publications, runtime, env)) {
            var delivery = message("course.search", payload("COURSE"));
            assertThat(consumer.process(new ReceivedMessage(UUID.randomUUID(), false, new byte[] {1})))
                    .isEqualTo(DeliveryDisposition.STALE);
            assertThat(consumer.process(new ReceivedMessage(UUID.randomUUID(), false, delivery.body())))
                    .isEqualTo(DeliveryDisposition.STALE);
            assertThat(consumer.process(message("other.route", payload("COURSE")))).isEqualTo(DeliveryDisposition.STALE);
            assertThat(consumer.process(delivery)).isEqualTo(DeliveryDisposition.DEFERRED);
            state(AsyncRuntimeState.GateState.OPEN, UUID.randomUUID());
            assertThat(consumer.process(delivery)).isEqualTo(DeliveryDisposition.STALE);
            state(AsyncRuntimeState.GateState.FENCED, epoch);
            assertThat(consumer.process(delivery)).isEqualTo(DeliveryDisposition.DEFERRED);
            verifyNoInteractions(publications);
            state(AsyncRuntimeState.GateState.OPEN, epoch);
            doThrow(new IllegalStateException("storage")).when(publications).register(any());
            assertThat(consumer.process(delivery)).isEqualTo(DeliveryDisposition.DEFERRED);
        }
        env.setProperty("RABBITMQ_CONSUMER_PASSWORD", " ");
        assertThatThrownBy(() -> config.searchMessaging(publications, runtime, env))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void checksSourceIdentityAndRetiresOnlyTheSuppliedScope() {
        state(AsyncRuntimeState.GateState.OPEN, epoch);
        try (var consumer = new SearchMessagingConfiguration().searchMessaging(publications, runtime, env)) {
            var material = payload("MATERIAL");
            assertThat(consumer.process(message("course.search", material))).isEqualTo(DeliveryDisposition.STALE);
            assertThat(consumer.process(message("qa.index.write", material))).isEqualTo(DeliveryDisposition.STALE);
            material.put("sourceRevision", 4);
            assertThat(consumer.process(message("qa.index.write", material))).isEqualTo(DeliveryDisposition.STALE);
            material.put("fileSetFingerprint", "files");
            var course = payload("COURSE");
            assertThat(consumer.process(message("qa.index.write", course))).isEqualTo(DeliveryDisposition.STALE);
            assertThat(consumer.process(message("qa.index.cleanup", material))).isEqualTo(DeliveryDisposition.STALE);
            for (Object invalid : new Object[] {-1, "2", false}) {
                course.put("publicationEpoch", invalid);
                assertThat(consumer.process(message("course.search", course))).isEqualTo(DeliveryDisposition.STALE);
            }
            verifyNoInteractions(publications);
            assertThat(consumer.process(message("qa.index.write", material))).isEqualTo(DeliveryDisposition.PROCESSED);
            var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, subject, version, 2, "input");
            verify(publications).register(new PublicationPort.Intent(candidate, null, 4L, "files"));
            material.put("scope", "scope-2");
            assertThat(consumer.process(message("qa.index.cleanup", material))).isEqualTo(DeliveryDisposition.PROCESSED);
            verify(publications).retire(new PublicationPort.RetiredScope(candidate, "scope-2"));
            course.put("publicationEpoch", 2);
            course.put("expectedPublishedContentId", version);
            assertThat(consumer.process(message("course.search", course))).isEqualTo(DeliveryDisposition.PROCESSED);
            verify(publications).register(new PublicationPort.Intent(new PublicationPort.Candidate(
                    PublicationPort.Kind.COURSE, subject, version, 2, "input"), version, null, null));
        }
    }

    private void state(AsyncRuntimeState.GateState gate, UUID recovery) {
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(gate, recovery, "1")));
    }

    private Map<String, Object> payload(String kind) {
        return new LinkedHashMap<>(Map.of("kind", kind, "subjectId", subject, "candidateId", version,
                "publicationEpoch", 2, "inputDigest", "input"));
    }

    private ReceivedMessage message(String route, Map<String, Object> payload) {
        var id = UUID.randomUUID();
        var message = new MessageEnvelope(id, epoch, MessageKind.TASK, "1", "search",
                "publication", subject, 1, UUID.randomUUID(), "project2.task", route, 1,
                JsonMapper.builder().build().writeValueAsString(payload), null, null);
        return new ReceivedMessage(id, true, new MessageEnvelopeCodec().encode(message));
    }
}
