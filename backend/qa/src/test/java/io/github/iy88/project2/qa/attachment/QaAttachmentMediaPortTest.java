package io.github.iy88.project2.qa.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.rag.QaMediaPort;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QaAttachmentMediaPortTest {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000051");
    private static final UUID SESSION = UUID.fromString("00000000-0000-4000-8000-000000000052");
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000053");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000054");
    private static final UUID FILE = UUID.fromString("00000000-0000-4000-8000-000000000055");
    private static final UUID IMAGE_ID = UUID.fromString("00000000-0000-4000-8000-000000000056");
    private static final UUID OBJECT = UUID.fromString("00000000-0000-4000-8000-000000000057");
    private static final byte[] PNG = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 1, 2, 3};

    private final QaAttachmentExtractionService extraction = mock(QaAttachmentExtractionService.class);
    private final MaterialSourcePorts materials = mock(MaterialSourcePorts.class);
    private final QaAttachmentMediaPort media = new QaAttachmentMediaPort(extraction, materials);

    @Test
    void evidenceImageCarriesRealObjectIdAndBudgetLimits() throws Exception {
        when(materials.isOpenable(VERSION)).thenReturn(new MaterialSourcePorts.Openable(true, null));
        when(materials.findVersionSnapshot(VERSION)).thenReturn(Optional.of(snapshot()));
        when(materials.evidenceImages(VERSION, FILE, "p=1")).thenReturn(List.of(image(PNG.length)));
        when(materials.readImage(VERSION, FILE, OBJECT, PNG.length)).thenReturn(Optional.of(PNG));
        var locator = new QaMediaPort.EvidenceLocator("e-1", MATERIAL, VERSION, FILE, new QaPorts.Locator("p=1", null, null));

        var prepared = media.readForEvidence(ACTOR, List.of(locator),
                new QaMediaPort.MediaBudget(2, 1024, 2048));

        assertThat(prepared.images()).singleElement().satisfies(item -> {
            assertThat(item.imageId()).isEqualTo(IMAGE_ID);
            assertThat(item.objectId()).isEqualTo(OBJECT);
            assertThat(item.attachmentId()).isNull();
            assertThat(item.materialVersionId()).isEqualTo(VERSION);
            assertThat(item.materialFileId()).isEqualTo(FILE);
            assertThat(item.locator()).isEqualTo("p=1");
            assertThat(item.content()).containsExactly(PNG);
        });
        assertThat(prepared.missing()).isEmpty();
    }

    @Test
    void evidenceImageOverBudgetIsMissingWithoutReadingAndUnknownStorageIsUnavailable() throws Exception {
        when(materials.isOpenable(VERSION)).thenReturn(new MaterialSourcePorts.Openable(true, null));
        when(materials.findVersionSnapshot(VERSION)).thenReturn(Optional.of(snapshot()));
        when(materials.evidenceImages(VERSION, FILE, "p=1")).thenReturn(List.of(image(PNG.length + 10)));
        var locator = new QaMediaPort.EvidenceLocator("e-1", MATERIAL, VERSION, FILE, new QaPorts.Locator("p=1", null, null));

        var prepared = media.readForEvidence(ACTOR, List.of(locator),
                new QaMediaPort.MediaBudget(2, 2, 2048));

        assertThat(prepared.missing()).singleElement()
                .extracting(QaMediaPort.MissingMedia::reason).isEqualTo("MEDIA_ITEM_TOO_LARGE");
        verify(materials, never()).readImage(any(), any(), any(), any(Long.class));

        when(materials.isOpenable(VERSION)).thenReturn(new MaterialSourcePorts.Openable(false, "WITHDRAWN"));
        assertThatThrownBy(() -> media.readForEvidence(ACTOR, List.of(locator),
                new QaMediaPort.MediaBudget(2, 2, 2048)))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(503));
    }

    @Test
    void generationMediaDelegatesToExtraction() {
        QaMediaPort.PreparedMedia expected = QaMediaPort.PreparedMedia.empty();
        when(extraction.prepareMedia(eq(ACTOR), eq(SESSION), any(), any())).thenReturn(expected);
        var refs = List.of(new QaPorts.AttachmentRef(UUID.randomUUID(), "a.txt", "text/plain", 1, Instant.now().plusSeconds(30), true, UUID.randomUUID()));
        var budget = new QaMediaPort.MediaBudget(2, 1024, 2048);

        var prepared = media.readForGeneration(ACTOR, SESSION, refs, budget);

        assertThat(prepared).isSameAs(expected);
        verify(extraction).prepareMedia(ACTOR, SESSION, refs, budget);
    }

    private static MaterialSourcePorts.VersionSnapshot snapshot() {
        return new MaterialSourcePorts.VersionSnapshot(MATERIAL, VERSION, FILE, "slides.pdf", "application/pdf", UUID.randomUUID(), "材料", "v1", Instant.parse("2026-12-01T00:00:00Z"), "PUBLISHED", "fp", 1, "hash", true);
    }

    private static MaterialSourcePorts.EvidenceImage image(long size) {
        return new MaterialSourcePorts.EvidenceImage(IMAGE_ID, OBJECT, MATERIAL, VERSION, FILE, "PAGE", "p=1", 1, "image/png", "p=1", checksum(PNG), size);
    }

    private static String checksum(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }
}
