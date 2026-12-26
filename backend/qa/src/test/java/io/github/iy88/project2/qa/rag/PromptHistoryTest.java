package io.github.iy88.project2.qa.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.qa.QaPorts;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PromptHistoryTest {
    private final UUID actor = UUID.randomUUID();
    private final UUID session = UUID.randomUUID();
    private final UUID question = UUID.randomUUID();
    private final UUID answer = UUID.randomUUID();
    private final UUID attachment = UUID.randomUUID();
    private final UUID object = UUID.randomUUID();
    private final UUID material = UUID.randomUUID();
    private final UUID version = UUID.randomUUID();
    private final UUID file = UUID.randomUUID();
    private final UUID figure = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-01-01T00:00:00Z");
    private final PromptHistory.Reader reader = mock(PromptHistory.Reader.class);
    private final QaMediaPort media = mock(QaMediaPort.class);
    private final PromptHistory history = new PromptHistory(reader, media);

    private List<QaPorts.FrozenMessage> path(UUID id, Instant expires) {
        var ref = new QaPorts.AttachmentRef(attachment, "map.png", "image/png", 2, expires, true, object);
        return List.of(new QaPorts.FrozenMessage("USER", id, "q", List.of(ref)),
                new QaPorts.FrozenMessage("ASSISTANT", answer, "a", List.of()));
    }

    private QaPorts.LlmMessage context(String text, QaPorts.ObjectReference ref) {
        return new QaPorts.LlmMessage(UUID.randomUUID(), "USER", "APPLICATION_CONTEXT", null,
                text, null, ref == null ? List.of() : List.of(ref));
    }

    private void prepare() {
        var upload = new QaPorts.ObjectReference(object, QaPorts.ObjectDomain.TEMP_ATTACHMENT_IMAGE,
                attachment, null, null, null, null, 2, 0, "CONTENT");
        var evidence = new QaPorts.ObjectReference(figure, QaPorts.ObjectDomain.MATERIAL_DERIVED_IMAGE,
                null, material, version, file, null, 3, 0, "CONTENT");
        when(reader.inputs(session, answer)).thenReturn(List.of(
                new QaPorts.LlmMessage(UUID.randomUUID(), "SYSTEM", "SYSTEM_TEMPLATE", null,
                        PromptAssembler.SYSTEM_PROMPT, null, List.of()),
                context("origin", null), context("attachment", upload), context("weak evidence", evidence),
                new QaPorts.LlmMessage(question, "USER", "QUESTION_VERSION", question, "q", null, List.of())));
        when(reader.sources(answer)).thenReturn(List.of(new QaPorts.CitationRecord(UUID.randomUUID(),
                answer, material, version, file, "title", "file", "course",
                List.of(new QaPorts.Locator("page", 0, 1)), "AVAILABLE", 1)));
        var first = new QaMediaPort.InlineMedia(UUID.randomUUID(), object, attachment, null, null, null,
                "image/png", "map", new byte[] {1, 2});
        var second = new QaMediaPort.InlineMedia(UUID.randomUUID(), figure, null, material, version, file,
                "image/png", "page", new byte[] {3});
        when(media.readForGeneration(any(), any(), any(), any()))
                .thenReturn(new QaMediaPort.PreparedMedia(List.of(first), null, null));
        when(media.readForEvidence(any(), any(), any()))
                .thenReturn(new QaMediaPort.PreparedMedia(List.of(second), null, null));
    }

    @Test
    void emptyRetrievalKeepsPriorWeakEvidenceAndBothMediaInPlace() {
        prepare();
        var prefix = history.restore(actor, session, path(question, null), RagPipeline.Budget.defaults(), now);
        var empty = new PromptMedia.Block(new AttachmentContext(1, List.of(), List.of()), List.of());
        var actual = new PromptAssembler().append(prefix.messages(), prefix.suffix(), "next", null,
                Map.of(), new RagContext(1, List.of()), RagPipeline.EvidenceStatus.EMPTY, List.of(), empty, List.of());
        assertThat(actual).extracting(RagMessage::text).containsExactly(PromptAssembler.SYSTEM_PROMPT,
                "origin", "attachment", "weak evidence", "q", "a", "next");
        assertThat(actual.get(2).images().getFirst().content()).containsExactly(1, 2);
        assertThat(actual.get(3).images().getFirst().content()).containsExactly(3);
        assertThat(prefix.images()).extracting(QaMediaPort.InlineMedia::objectId).containsExactly(object, figure);
    }

    @Test
    void rejectsOtherBranchesMissingTraceAndExpiredOrRemovedMedia() {
        prepare();
        var limits = RagPipeline.Budget.defaults();
        assertThatThrownBy(() -> history.restore(actor, session, path(UUID.randomUUID(), null), limits, now))
                .isInstanceOf(RagException.class).hasMessageContaining("another branch");
        assertThatThrownBy(() -> history.restore(actor, session, path(question, now), limits, now))
                .isInstanceOf(RagException.class).hasMessageContaining("attachment unavailable");
        when(media.readForEvidence(any(), any(), any())).thenReturn(QaMediaPort.PreparedMedia.empty());
        assertThatThrownBy(() -> history.restore(actor, session, path(question, null), limits, now))
                .isInstanceOf(RagException.class).hasMessageContaining("media unavailable");
        when(reader.inputs(session, answer)).thenReturn(List.of());
        assertThatThrownBy(() -> history.restore(actor, session, path(question, null), limits, now))
                .isInstanceOf(RagException.class).hasMessageContaining("missing");
    }

    @Test
    void neverTruncatesHistoryToFitItemCountOrByteLimits() {
        prepare();
        for (var limits : List.of(new RagPipeline.Budget(4, 4000, 1, 10, 10),
                new RagPipeline.Budget(4, 4000, 2, 1, 10), new RagPipeline.Budget(4, 4000, 2, 10, 2))) {
            assertThatThrownBy(() -> history.restore(actor, session, path(question, null), limits, now))
                    .isInstanceOf(RagException.class).hasMessageContaining("budget");
        }
    }
}
