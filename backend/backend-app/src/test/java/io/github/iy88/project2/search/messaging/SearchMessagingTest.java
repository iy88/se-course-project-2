package io.github.iy88.project2.search.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.IndexMessageCodec;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.index.IndexExecutionStore;
import io.github.iy88.project2.search.index.IndexExecutor;
import io.github.iy88.project2.search.index.IndexGenerationStore;
import io.github.iy88.project2.search.index.IndexAttempt;
import io.github.iy88.project2.search.index.IndexWorkScheduler;
import io.github.iy88.project2.search.index.IndexWorker;
import java.math.BigInteger;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;

class SearchMessagingTest {
    private final UUID epoch = UUID.randomUUID();
    private final UUID subject = UUID.randomUUID();
    private final UUID version = UUID.randomUUID();
    private final PublicationPort publications = mock(PublicationPort.class);
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final IndexMessageCodec indexCodec = new IndexMessageCodec();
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
    void roundTripsProductionEncodedMessagesThroughTheTaskEnvelope() {
        state(AsyncRuntimeState.GateState.OPEN, epoch);
        try (var consumer = new SearchMessagingConfiguration().searchMessaging(publications, runtime, env)) {
            var courseCandidate = new PublicationPort.Candidate(
                    PublicationPort.Kind.COURSE, subject, version, 2, "input");
            var course = new PublicationPort.Intent(courseCandidate, version, null, null);
            assertThat(consumer.process(message(indexCodec.encode(course))))
                    .isEqualTo(DeliveryDisposition.PROCESSED);
            verify(publications).register(course);

            var materialId = UUID.randomUUID();
            var materialCandidate = new PublicationPort.Candidate(
                    PublicationPort.Kind.MATERIAL, subject, materialId, 3, "material-input");
            var material = new PublicationPort.Intent(materialCandidate, null, 4L, "files");
            assertThat(consumer.process(message(indexCodec.encode(material))))
                    .isEqualTo(DeliveryDisposition.PROCESSED);
            verify(publications).register(material);

            var courseCleanup = new PublicationPort.RetiredScope(courseCandidate, "scope-course");
            assertThat(consumer.process(message(indexCodec.encode(courseCleanup))))
                    .isEqualTo(DeliveryDisposition.PROCESSED);
            verify(publications).retire(courseCleanup);

            var materialCleanup = new PublicationPort.RetiredScope(materialCandidate, "scope-material");
            assertThat(consumer.process(message(indexCodec.encode(materialCleanup))))
                    .isEqualTo(DeliveryDisposition.PROCESSED);
            verify(publications).retire(materialCleanup);
        }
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
            var cleanup = payload("MATERIAL");
            cleanup.put("scope", "scope-2");
            assertThat(consumer.process(message("qa.index.cleanup", cleanup))).isEqualTo(DeliveryDisposition.PROCESSED);
            verify(publications).retire(new PublicationPort.RetiredScope(candidate, "scope-2"));
            course.put("publicationEpoch", 2);
            course.put("expectedPublishedContentId", version);
            assertThat(consumer.process(message("course.search", course))).isEqualTo(DeliveryDisposition.PROCESSED);
            verify(publications).register(new PublicationPort.Intent(new PublicationPort.Candidate(
                    PublicationPort.Kind.COURSE, subject, version, 2, "input"), version, null, null));
        }
    }

    @Test
    void rejectsUnexpectedFieldsDuplicateKeysTrailingJsonAndForeignEnvelopes() {
        state(AsyncRuntimeState.GateState.OPEN, epoch);
        try (var consumer = new SearchMessagingConfiguration().searchMessaging(publications, runtime, env)) {
            var material = payload("MATERIAL");
            material.put("sourceRevision", 4);
            material.put("fileSetFingerprint", "files");
            material.put("expectedPublishedContentId", version);
            var unexpectedMaterial = consumer.settle(message("qa.index.write", material));
            assertThat(unexpectedMaterial.disposition()).isEqualTo(DeliveryDisposition.STALE);
            assertThat(unexpectedMaterial.problem())
                    .isEqualTo("Index payload field expectedPublishedContentId is not allowed");

            var course = payload("COURSE");
            course.put("scope", "scope-1");
            assertThat(consumer.settle(message("course.search", course)).problem())
                    .isEqualTo("Index payload field scope is not allowed");

            assertThat(consumer.settle(raw("course.search", "{\"kind\":\"COURSE\",\"kind\":\"COURSE\"}")).problem())
                    .isEqualTo("the payload is not JSON");
            String trailing = JsonMapper.builder().build().writeValueAsString(payload("COURSE")) + "{}";
            assertThat(consumer.settle(raw("course.search", trailing)).problem())
                    .isEqualTo("the payload is not JSON");

            String payloadRef = JsonMapper.builder().build().writeValueAsString(payload("COURSE"));
            assertThat(consumer.settle(raw("course.search", payloadRef, MessageKind.EVENT, "1", subject)).problem())
                    .isEqualTo("Index envelope kind is not TASK");
            assertThat(consumer.settle(raw("course.search", payloadRef, MessageKind.TASK, "2", subject)).problem())
                    .isEqualTo("Index envelope schemaVersion is not 1");
            assertThat(consumer.settle(raw("course.search", payloadRef, MessageKind.TASK, "1", UUID.randomUUID()))
                    .problem()).isEqualTo("Index envelope sourceId differs from payload subjectId");
            verifyNoInteractions(publications);
        }
    }

    @Test
    void aPayloadThatIsNotJsonIsDroppedInsteadOfBeingRetriedForever() {
        state(AsyncRuntimeState.GateState.OPEN, epoch);
        try (var consumer = new SearchMessagingConfiguration().searchMessaging(publications, runtime, env)) {
            for (String payloadRef : new String[] {"not json", "[]", "\"text\"", "{}"}) {
                assertThat(consumer.process(raw("course.search", payloadRef))).isEqualTo(DeliveryDisposition.STALE);
                assertThat(consumer.process(raw("qa.index.cleanup", payloadRef))).isEqualTo(DeliveryDisposition.STALE);
            }
            verifyNoInteractions(publications);
        }
    }

    @Test
    void wakesAfterCommittedRegisterAndRetireForAllThreeRoutesAndIsolatesWakeFailure() {
        state(AsyncRuntimeState.GateState.OPEN, epoch);
        var wake = mock(Runnable.class);
        try (var consumer = new SearchMessagingConfiguration()
                .searchMessaging(publications, runtime, wake, env)) {
            var courseCandidate = new PublicationPort.Candidate(
                    PublicationPort.Kind.COURSE, subject, version, 2, "input");
            var course = new PublicationPort.Intent(courseCandidate, null, null, null);
            var materialCandidate = new PublicationPort.Candidate(
                    PublicationPort.Kind.MATERIAL, subject, UUID.randomUUID(), 2, "input");
            var material = new PublicationPort.Intent(materialCandidate, null, 4L, "files");
            var cleanup = new PublicationPort.RetiredScope(courseCandidate, "scope-2");

            var order = inOrder(publications, wake);
            assertThat(consumer.process(message(indexCodec.encode(course))))
                    .isEqualTo(DeliveryDisposition.PROCESSED);
            order.verify(publications).register(course);
            order.verify(wake).run();
            assertThat(consumer.process(message(indexCodec.encode(material))))
                    .isEqualTo(DeliveryDisposition.PROCESSED);
            assertThat(consumer.process(message(indexCodec.encode(cleanup))))
                    .isEqualTo(DeliveryDisposition.PROCESSED);
            verify(publications).register(material);
            verify(publications).retire(cleanup);
            verify(wake, times(3)).run();

            assertThat(consumer.process(message("other.route", payload("COURSE"))))
                    .isEqualTo(DeliveryDisposition.STALE);
            verify(wake, times(3)).run();

            doThrow(new IllegalStateException("wake")).when(wake).run();
            assertThat(consumer.process(message(indexCodec.encode(course))))
                    .isEqualTo(DeliveryDisposition.PROCESSED);
            verify(wake, times(4)).run();
        }
    }

    @Test
    void consumerReturnsWithoutWaitingForIndexExecution() throws Exception {
        state(AsyncRuntimeState.GateState.OPEN, epoch);
        var store = mock(IndexExecutionStore.class);
        var executor = mock(IndexExecutor.class);
        var generations = mock(IndexGenerationStore.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<SearchProjection> projections = mock(ObjectProvider.class);
        var attempt = new IndexAttempt(PublicationPort.Kind.COURSE, subject, version, 2, 1, "input",
                null, null, null, "RUNNING", null, null, null, null, null, null, null, null, null);
        var claim = new IndexExecutionStore.Claim(attempt, epoch);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(store.claimDue()).thenReturn(Optional.of(claim), Optional.empty());
        when(store.claimCleanup()).thenReturn(Optional.empty());
        when(store.nextDueAt(any())).thenReturn(Optional.empty());
        doAnswer(invocation -> {
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("execution was not released");
            }
            return null;
        }).when(executor).execute(claim);

        try (var scheduler = new IndexWorkScheduler(Clock.systemUTC());
                var pool = Executors.newSingleThreadExecutor()) {
            var worker = new IndexWorker(store, executor, projections, generations, scheduler,
                    Clock.systemUTC());
            try (var consumer = new SearchMessagingConfiguration()
                    .searchMessaging(publications, runtime, worker::wake, env)) {
                var candidate = new PublicationPort.Candidate(
                        PublicationPort.Kind.COURSE, subject, version, 2, "input");
                var future = pool.submit(() -> consumer.process(
                        message(indexCodec.encode(new PublicationPort.Intent(candidate, null, null, null)))));
                assertThat(future.get(2, TimeUnit.SECONDS)).isEqualTo(DeliveryDisposition.PROCESSED);
                assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
                release.countDown();
            }
        }
    }

    @Test
    void namesTheFormatProblemOfADroppedDeliveryAndReportsNothingForAnExpiredOne() {
        state(AsyncRuntimeState.GateState.OPEN, epoch);
        try (var consumer = new SearchMessagingConfiguration().searchMessaging(publications, runtime, env)) {
            assertThat(consumer.settle(new ReceivedMessage(UUID.randomUUID(), false, new byte[] {1})).problem())
                    .isEqualTo("the task envelope cannot be decoded");
            var delivery = message("course.search", payload("COURSE"));
            assertThat(consumer.settle(new ReceivedMessage(UUID.randomUUID(), false, delivery.body())).problem())
                    .isEqualTo("the envelope messageId differs from the delivery");
            assertThat(consumer.settle(message("other.route", payload("COURSE"))).problem())
                    .isEqualTo("route other.route to project2.task is not an index route");
            assertThat(consumer.settle(raw("course.search", "not json")).problem())
                    .isEqualTo("the payload is not JSON");
            assertThat(consumer.settle(raw("course.search", "[]")).problem())
                    .isEqualTo("the payload is not a JSON object");

            // The sample of the public contract and a serialized Intent both lack the accepted fields.
            for (String sample : new String[] {
                "{\"courseId\":\"c1\",\"candidateContentId\":\"p9\",\"reviewRequestId\":\"r9\","
                        + "\"publicationEpoch\":7,\"expectedPublishedContentId\":\"p7\","
                        + "\"inputDigest\":\"sha256:example\"}",
                "{\"candidate\":{\"kind\":\"COURSE\",\"subjectId\":\"" + subject + "\","
                        + "\"candidateId\":\"" + version + "\",\"publicationEpoch\":2,"
                        + "\"inputDigest\":\"input\"},\"expectedPublishedContentId\":null}"}) {
                var settlement = consumer.settle(raw("course.search", sample));
                assertThat(settlement.disposition()).isEqualTo(DeliveryDisposition.STALE);
                assertThat(settlement.problem()).isEqualTo("Index payload field kind is missing or not text");
            }

            Map<String, Object> course = payload("COURSE");
            course.put("subjectId", "not-a-uuid");
            assertThat(consumer.settle(message("course.search", course)).problem())
                    .isEqualTo("Index payload field subjectId is not a UUID");
            course.put("subjectId", subject);
            course.put("kind", "LECTURE");
            assertThat(consumer.settle(message("course.search", course)).problem())
                    .isEqualTo("Index payload field kind is unknown");
            course.put("kind", "MATERIAL");
            assertThat(consumer.settle(message("course.search", course)).problem())
                    .isEqualTo("Index route and candidate kind differ");
            course.put("kind", "COURSE");
            // An epoch beyond a long must not silently become another number, such as zero.
            course.put("publicationEpoch", new BigInteger("18446744073709551616"));
            assertThat(consumer.settle(message("course.search", course)).problem())
                    .isEqualTo("Index payload number publicationEpoch is invalid");
            assertThat(consumer.settle(message("qa.index.write", payload("MATERIAL"))).problem())
                    .isEqualTo("Material index intent lacks source identity");
            assertThat(consumer.settle(message("qa.index.cleanup", Map.of("kind", "MATERIAL"))).problem())
                    .isEqualTo("Index payload field subjectId is missing or not text");

            // A delivery of an earlier recovery is expired, which is no format problem.
            state(AsyncRuntimeState.GateState.OPEN, UUID.randomUUID());
            var expired = consumer.settle(delivery);
            assertThat(expired.disposition()).isEqualTo(DeliveryDisposition.STALE);
            assertThat(expired.problem()).isNull();
            verifyNoInteractions(publications);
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
        return raw(route, JsonMapper.builder().build().writeValueAsString(payload));
    }

    private ReceivedMessage message(IndexMessageCodec.RoutedPayload encoded) {
        return raw(encoded.routingKey(), encoded.payloadRef());
    }

    private ReceivedMessage raw(String route, String payloadRef) {
        return raw(route, payloadRef, MessageKind.TASK, "1", subject);
    }

    private ReceivedMessage raw(String route, String payloadRef, MessageKind kind, String schemaVersion,
            UUID sourceId) {
        var id = UUID.randomUUID();
        var message = new MessageEnvelope(id, epoch, kind, schemaVersion, "search",
                "publication", sourceId, 1, UUID.randomUUID(), IndexMessageCodec.DESTINATION, route, 1,
                payloadRef, null, null);
        return new ReceivedMessage(id, true, new MessageEnvelopeCodec().encode(message));
    }
}
