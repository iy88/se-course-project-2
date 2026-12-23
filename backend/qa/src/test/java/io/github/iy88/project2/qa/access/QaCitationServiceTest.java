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
        when(content.citation(CITATION)).thenReturn(Optional.of(new QaPorts.CitationRecord(CITATION, ANSWER, MATERIAL, VERSION, FILE, "notes", "notes.pdf", "course", List.of(new QaPorts.Locator("p=3", null, null)), "AVAILABLE", null)));
        when(materials.openCitation(eq(ACTOR), eq(AccessLevel.STUDENT), eq(MATERIAL), eq(VERSION), eq(FILE),
                eq(COURSE), eq(SECTION), eq(VISIT), eq(NOW)))
                .thenReturn(MaterialSourcePorts.OpenResult.opened("https://oss.example/get"));
    }

    @Test
    void opensExactCitationWithVerifiedSessionOrigin() {
        String url = service.open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, CITATION, VISIT);
        assertThat(url).isEqualTo("https://oss.example/get#page=3");
        verify(content).citation(CITATION);
    }

    @Test
    void pdfOpenUsesFirstLocatorPageAndLeavesNonPdfOrUnsignedLocationUnchanged() {
        when(materials.openCitation(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(MaterialSourcePorts.OpenResult.opened("https://oss.example/get?sig=1"))
                .thenReturn(MaterialSourcePorts.OpenResult.opened("https://oss.example/doc?sig=1"))
                .thenReturn(MaterialSourcePorts.OpenResult.opened("https://oss.example/get?sig=1#page=2"))
                .thenReturn(MaterialSourcePorts.OpenResult.opened("https://oss.example/get?sig=1#view=Fit"));
        assertThat(service.open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, CITATION, UUID.randomUUID()))
                .isEqualTo("https://oss.example/get?sig=1#page=3");

        when(content.citation(CITATION)).thenReturn(Optional.of(new QaPorts.CitationRecord(CITATION, ANSWER, MATERIAL, VERSION, FILE, "notes", "slides.pptx", null, List.of(new QaPorts.Locator("p=3", null, null)), "AVAILABLE", null)));
        assertThat(service.open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, CITATION, UUID.randomUUID()))
                .isEqualTo("https://oss.example/doc?sig=1");

        when(content.citation(CITATION)).thenReturn(Optional.of(new QaPorts.CitationRecord(CITATION, ANSWER, MATERIAL, VERSION, FILE, "notes", "notes.pdf", null, List.of(new QaPorts.Locator("p=7", null, null)), "AVAILABLE", null)));
        assertThat(service.open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, CITATION, UUID.randomUUID()))
                .isEqualTo("https://oss.example/get?sig=1#page=7");
        assertThat(service.open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, CITATION, UUID.randomUUID()))
                .isEqualTo("https://oss.example/get?sig=1#view=Fit&page=7");
    }

    @Test
    void nonPdfLocatorsOpenTheExactFrozenFileWithoutRewritingTheRedirect() {
        when(materials.openCitation(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(MaterialSourcePorts.OpenResult.opened("https://oss.example/slides?sig=1"))
                .thenReturn(MaterialSourcePorts.OpenResult.opened("https://oss.example/table?sig=1"));
        when(content.citation(CITATION)).thenReturn(Optional.of(new QaPorts.CitationRecord(CITATION, ANSWER, MATERIAL, VERSION, FILE, "slides", "slides.pptx", null, List.of(new QaPorts.Locator("slide=3", 10, 20)), "AVAILABLE", null)));
        assertThat(service.open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, CITATION, VISIT))
                .isEqualTo("https://oss.example/slides?sig=1");

        when(content.citation(CITATION)).thenReturn(Optional.of(new QaPorts.CitationRecord(CITATION, ANSWER, MATERIAL, VERSION, FILE, "sheet", "grades.xlsx", null, List.of(new QaPorts.Locator("sheet=2&cell=B7", null, null)), "AVAILABLE", null)));
        assertThat(service.open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, CITATION, UUID.randomUUID()))
                .isEqualTo("https://oss.example/table?sig=1");
        verify(materials, org.mockito.Mockito.times(2)).openCitation(eq(ACTOR), eq(AccessLevel.STUDENT),
                eq(MATERIAL), eq(VERSION), eq(FILE), eq(COURSE), eq(SECTION), any(), eq(NOW));
    }

    @Test
    void missingCitationOrAnswerIsNotFoundBeforeMaterialAuthorization() {
        when(content.citation(CITATION)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, CITATION, VISIT))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(404));
        verify(materials, never()).openCitation(any(), any(), any(), any(), any(), any(), any(), any(), any());

        when(content.citation(CITATION)).thenReturn(Optional.of(new QaPorts.CitationRecord(CITATION, ANSWER, MATERIAL, VERSION, FILE, "notes", "notes.pdf", null, List.of(new QaPorts.Locator("p=3", null, null)), "AVAILABLE", null)));
        when(reads.readOwnedSnapshot(ACTOR, SESSION, ANSWER)).thenReturn(new QaViews.SessionSnapshot(SESSION, null, "1", "1", null, null, null, null, List.of(new QaViews.AssistantMessageView(UUID.randomUUID(), null, "ASSISTANT", "COMPLETED", null, "", QaViews.QueryTokenUsage.unknown(), NOW, NOW, null, null)), List.of(), QaViews.ContextUsage.unavailable(), List.of(), null, null, null));
        assertThatThrownBy(() -> service.open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, CITATION, VISIT))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(404));
        verify(materials, never()).openCitation(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void rejectsCitationFromAnotherAnswerOrDeletedAnswerBeforeMaterialAccess() {
        when(content.citation(CITATION)).thenReturn(Optional.of(new QaPorts.CitationRecord(CITATION, UUID.randomUUID(), MATERIAL, VERSION, FILE, "notes", "notes.pdf", null, List.of(), "AVAILABLE", null)));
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
                        failure -> {
                            assertThat(failure.statusCode()).isEqualTo(503);
                            assertThat(failure.code()).isEqualTo("STORAGE_UNAVAILABLE");
                        });
    }

    @Test
    void visitTargetConflictKeepsItsOwnConflictSemantics() {
        when(materials.openCitation(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new MaterialSourcePorts.OpenResult(null, "VISIT_TARGET_CONFLICT", false));
        assertThatThrownBy(() -> service.open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, CITATION, VISIT))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> {
                            assertThat(failure.statusCode()).isEqualTo(409);
                            assertThat(failure.code()).isEqualTo("VISIT_TARGET_CONFLICT");
                        });

        when(materials.openCitation(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(MaterialSourcePorts.OpenResult.unavailable("DEPENDENCY_UNAVAILABLE"));
        assertThatThrownBy(() -> service.open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, CITATION, VISIT))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> {
                            assertThat(failure.statusCode()).isEqualTo(503);
                            assertThat(failure.code()).isEqualTo("DEPENDENCY_UNAVAILABLE");
                        });
    }

    @Test
    void nullCitationInputsAreRejectedBeforeReadingTheSession() {
        assertThatThrownBy(() -> service.open(ACTOR, AccessLevel.STUDENT, null, ANSWER, CITATION, VISIT))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(404));
        assertThatThrownBy(() -> service.open(ACTOR, AccessLevel.STUDENT, SESSION, ANSWER, null, VISIT))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(404));
        verify(reads, never()).readOwnedSnapshot(any(), any(), any());
    }

    private static QaViews.SessionSnapshot snapshot() {
        return new QaViews.SessionSnapshot(SESSION, new QaViews.OriginView("SECTION", COURSE, SECTION, null, new QaViews.TitleSnapshots("course", "section", null)), "1", "1", ANSWER, null, null, null, List.of(new QaViews.AssistantMessageView(ANSWER, null, "ASSISTANT", "COMPLETED", null, "", QaViews.QueryTokenUsage.unknown(), NOW, NOW, null, null)), List.of(), QaViews.ContextUsage.unavailable(), List.of(), null, null, null);
    }
}
