package io.github.iy88.project2.qa.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.attachment.QaAttachmentEntity;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import io.github.iy88.project2.qa.attachment.QaAttachmentObjectEntity;
import io.github.iy88.project2.qa.attachment.QaAttachmentObjectRepository;
import io.github.iy88.project2.qa.attachment.QaAttachmentRepository;
import io.github.iy88.project2.qa.attachment.QaAttachmentStorage;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class QaDependencyAccessTest {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000051");
    private static final UUID SESSION = UUID.fromString("00000000-0000-4000-8000-000000000052");
    private static final UUID ANSWER = UUID.fromString("00000000-0000-4000-8000-000000000053");
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000054");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000055");
    private static final UUID FILE = UUID.fromString("00000000-0000-4000-8000-000000000056");
    private static final UUID ATTACHMENT = UUID.fromString("00000000-0000-4000-8000-000000000057");
    private static final UUID OBJECT = UUID.fromString("00000000-0000-4000-8000-000000000058");
    private static final UUID CITATION = UUID.fromString("00000000-0000-4000-8000-000000000059");
    private static final Instant NOW = Instant.parse("2026-12-21T05:00:00Z");
    private static final String CHECKSUM = "a".repeat(64);

    private final QaPorts.ContentReader content = mock(QaPorts.ContentReader.class);
    private final MaterialSourcePorts materials = mock(MaterialSourcePorts.class);
    private final QaAttachmentRepository attachments = mock(QaAttachmentRepository.class);
    private final QaAttachmentObjectRepository objects = mock(QaAttachmentObjectRepository.class);
    private final QaAttachmentStorage storage = mock(QaAttachmentStorage.class);
    private QaDependencyAccess access;

    @BeforeEach
    void setup() throws Exception {
        access = new QaDependencyAccess(content, materials, attachments, objects, storage,
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(content.citationsByAnswer(ANSWER)).thenReturn(List.of(new QaPorts.CitationRecord(CITATION, ANSWER,
                MATERIAL, VERSION, FILE, "notes", "notes.pdf", null, List.of(new QaPorts.Locator("p=1", null, null)),
                "AVAILABLE")));
        when(materials.isOpenable(VERSION)).thenReturn(new MaterialSourcePorts.Openable(true, null));
        when(attachments.findOwned(SESSION, Set.of(ATTACHMENT))).thenReturn(List.of(attachment()));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object()));
        when(storage.stat("prefix/key")).thenReturn(Optional.of(new QaAttachmentStorage.ObjectStat(12,
                "application/pdf", CHECKSUM, new byte[] {'%', 'P', 'D', 'F'})));
    }

    @Test
    void validDependenciesLockSourcesAndValidateCurrentFingerprint() {
        var dependencies = dependencies();

        var stamp = access.probe(dependencies);
        assertThat(stamp.fingerprint()).isNotBlank();
        access.lockSourcesInTx(dependencies);
        assertThat(access.validateLockedDependenciesInTx(dependencies, stamp).state())
                .isEqualTo(QaPorts.DependencyState.VALID);

        verify(materials).lockSources(List.of(VERSION));
        verify(attachments).lockOwned(SESSION, Set.of(ATTACHMENT));
    }

    @Test
    void changedMaterialOrExpiredAttachmentBecomesInvalid() {
        var dependencies = dependencies();
        var stamp = access.probe(dependencies);

        when(materials.isOpenable(VERSION)).thenReturn(
                new MaterialSourcePorts.Openable(false, "MATERIAL_VERSION_SUPERSEDED"));
        assertThat(access.validateLockedDependenciesInTx(dependencies, stamp).state())
                .isEqualTo(QaPorts.DependencyState.INVALID);

        when(materials.isOpenable(VERSION)).thenReturn(new MaterialSourcePorts.Openable(true, null));
        when(attachments.findOwned(SESSION, Set.of(ATTACHMENT))).thenReturn(List.of(new QaAttachmentEntity(
                ATTACHMENT, SESSION, OBJECT, "notes.pdf", "application/pdf", 12, NOW.minusSeconds(100),
                NOW.minusSeconds(1))));
        assertThat(access.validateLockedDependenciesInTx(dependencies, stamp).state())
                .isEqualTo(QaPorts.DependencyState.INVALID);
    }

    @Test
    void missingStorageObjectMarksProbeInvalidAndIOExceptionIsUnavailable() throws Exception {
        when(storage.stat("prefix/key")).thenReturn(Optional.empty());
        var stamp = access.probe(dependencies());
        assertThat(stamp.fingerprint()).startsWith("missing:");
        assertThat(access.validateLockedDependenciesInTx(dependencies(),
                new QaPorts.ProbeStamp("missing:abc")).state()).isEqualTo(QaPorts.DependencyState.INVALID);

        when(storage.stat("prefix/key")).thenThrow(new IOException("down"));
        assertThatThrownBy(() -> access.probe(dependencies()))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(503));
    }

    @Test
    void attachmentsWithoutMaterialCachedCopyAreStillLockedAndValidated() {
        var withoutAttachments = new QaPorts.DependencySet(ACTOR, SESSION,
                List.of(QaPorts.MessageRef.user(UUID.randomUUID())), Set.of());
        var stamp = access.probe(withoutAttachments);
        access.lockSourcesInTx(withoutAttachments);
        assertThat(access.validateLockedDependenciesInTx(withoutAttachments, stamp).state())
                .isEqualTo(QaPorts.DependencyState.VALID);
        verify(attachments, never()).findOwned(any(), anyCollection());
    }

    private static QaPorts.DependencySet dependencies() {
        return new QaPorts.DependencySet(ACTOR, SESSION, List.of(QaPorts.MessageRef.assistant(ANSWER)),
                Set.of(ATTACHMENT));
    }

    private static QaAttachmentEntity attachment() {
        return new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf", "application/pdf", 12,
                NOW.minusSeconds(10), NOW.plusSeconds(3600));
    }

    private static QaAttachmentObjectEntity object() {
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf",
                NOW.minusSeconds(10));
        object.confirm(12, CHECKSUM, "application/pdf");
        return object;
    }
}
