package io.github.iy88.project2.qa.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class QaCitationServiceTest {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000061");
    private static final UUID SESSION = UUID.fromString("00000000-0000-4000-8000-000000000062");
    private static final UUID ANSWER = UUID.fromString("00000000-0000-4000-8000-000000000063");
    private static final UUID CITATION = UUID.fromString("00000000-0000-4000-8000-000000000064");
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000065");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000066");
    private static final UUID FILE = UUID.fromString("00000000-0000-4000-8000-000000000067");
    private static final UUID COURSE = UUID.fromString("00000000-0000-4000-8000-000000000068");
    private static final UUID SECTION = UUID.fromString("00000000-0000-4000-8000-000000000069");
    private static final UUID VISIT = UUID.fromString("00000000-0000-4000-8000-000000000070");
    private static final Instant NOW = Instant.parse("2026-12-21T05:00:00Z");

    private final QaPorts.QaReadPort reads = mock(QaPorts.QaReadPort.class);
    private final QaPorts.ContentReader content = mock(QaPorts.ContentReader.class);
    private final MaterialSourcePorts materials = mock(MaterialSourcePorts.class);
    private QaCitationService service;

    @BeforeEach
    void setup() {
        service = new QaCitationService(reads, content, materials, Clock.fixed(NOW, ZoneOffset.UTC));
        when(reads.readOwnedSnapshot(ACTOR, SESSION, ANSWER)).thenReturn(snapshot());
        when(content.citation(CITATION)).thenReturn(Optional.of(new QaPorts.CitationRecord(CITATION, ANSWER,
                MATERIAL, VERSION, FILE, "notes", "notes.pdf", "course",
                List.of(new QaPorts.Locator("p=3", null, null)), "AVAILABLE")));
        when(materials.openCitation(eq(ACTOR), eq(AccessLevel.STUDENT), eq(MATERIAL), eq(VERSION), eq(FILE),
                eq(COURSE), eq(SECTION), eq(VISIT), eq(NOW)))
                .thenReturn(MaterialSourcePorts.OpenResult.opened("https://oss.example/get"));
    }

    @Test
    void opensExactCitationWithVerifiedSessionOrigin() {
        String url = service.open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, CITATION, VISIT);
        assertThat(url).isEqualTo("https://oss.example/get");
        verify(content).citation(CITATION);
    }

    @Test
    void rejectsCitationFromAnotherAnswerOrDeletedAnswerBeforeMaterialAccess() {
        when(content.citation(CITATION)).thenReturn(Optional.of(new QaPorts.CitationRecord(CITATION,
                UUID.randomUUID(), MATERIAL, VERSION, FILE, "notes", "notes.pdf", null,
                List.of(), "AVAILABLE")));
        assertThatThrownBy(() -> service.open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, CITATION, VISIT))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(404));
        verify(materials, never()).openCitation(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void materialRejectionMapsToSourceUnavailableAndStorageFaultToUnavailable() {
        when(materials.openCitation(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(MaterialSourcePorts.OpenResult.sourceUnavailable());
        assertThatThrownBy(() -> service.open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, CITATION, VISIT))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> {
                            assertThat(failure.statusCode()).isEqualTo(409);
                            assertThat(failure.code()).isEqualTo("SOURCE_UNAVAILABLE");
                        });

        when(materials.openCitation(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(MaterialSourcePorts.OpenResult.unavailable("STORAGE_UNAVAILABLE"));
        assertThatThrownBy(() -> service.open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, CITATION, VISIT))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(503));
    }

    private static QaViews.SessionSnapshot snapshot() {
        return new QaViews.SessionSnapshot(SESSION,
                new QaViews.OriginView("SECTION", COURSE, SECTION, null,
                        new QaViews.TitleSnapshots("course", "section", null)),
                "1", "1", ANSWER, null, null, null,
                List.of(new QaViews.AssistantMessageView(ANSWER, null, "COMPLETED", List.of(),
                        QaViews.QueryTokenUsage.unknown(), NOW, NOW, null)),
                List.of(), QaViews.ContextUsage.unavailable(), List.of(), null);
    }
}
