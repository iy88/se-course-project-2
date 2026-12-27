package io.github.iy88.project2.qa.access;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionRef;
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
import io.github.iy88.project2.qa.attachment.QaAttachmentLifecycle;
import io.github.iy88.project2.qa.attachment.QaAttachmentObjectEntity;
import io.github.iy88.project2.qa.attachment.QaAttachmentObjectRepository;
import io.github.iy88.project2.qa.attachment.QaAttachmentRepository;
import io.github.iy88.project2.qa.attachment.QaAttachmentStorage;
import io.github.iy88.project2.qa.attachment.QaAttachmentTasks;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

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
    private final QaAttachmentTasks tasks = mock(QaAttachmentTasks.class);
    private final QaAttachmentEntity attachment = attachment();
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private QaAttachmentLifecycle lifecycle;
    private final CoursePorts.HistoryAccess courses = mock(CoursePorts.HistoryAccess.class);
    private QaDependencyAccess access;

    @BeforeEach
    void setup() throws Exception {
        var transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
        lifecycle = new QaAttachmentLifecycle(attachments, storage, tasks, transactionManager, objects);
        access = new QaDependencyAccess(content, materials, attachments, objects, lifecycle, clock, courses);
        when(content.historySources(any(), any())).thenCallRealMethod();
        when(content.sentVersionIds(any())).thenCallRealMethod();
        when(content.sentSourcesForAnswers(List.of(ANSWER))).thenReturn(List.of(source(ANSWER, VERSION)));
        when(materials.openability(List.of(VERSION))).thenReturn(
                Map.of(VERSION, new MaterialSourcePorts.Openable(true, null)));
        when(attachments.findOwned(SESSION, Set.of(ATTACHMENT))).thenReturn(List.of(attachment));
        when(attachments.lockOwned(SESSION, Set.of(ATTACHMENT))).thenReturn(List.of(attachment));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object()));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object()));
        when(storage.probe("prefix/key")).thenReturn(Optional.of(metadata(null)));
    }

    @Test
    void validDependenciesLockSourcesAndValidateCurrentFingerprint() {
        var dependencies = dependencies();

        var stamp = access.probe(dependencies);
        assertThat(stamp.fingerprint()).isNotBlank();
        access.lockSourcesInTx(stamp, List.of());
        verify(attachments, never()).lockOwned(any(), anyCollection());
        assertThat(access.validateLockedDependenciesInTx(dependencies, stamp).state())
                .isEqualTo(QaPorts.DependencyState.VALID);

        verify(materials).lockSources(List.of(VERSION), List.of());
        verify(attachments).lockOwned(SESSION, Set.of(ATTACHMENT));
    }

    @Test
    void courseOnlyHistoryRequiresTheSamePublishedContentButSharedFilesRemainGlobal() {
        var identity = new CoursePorts.ActiveCourseIdentity(UUID.randomUUID(), UUID.randomUUID(), 2L);
        var ref = new SectionRef(identity.courseId(), identity.contentId(), UUID.randomUUID(),
                "SECTION_BODY", 2L, "model", "scope", "chunk");
        var path = new QaPorts.DependencySet(ACTOR, SESSION, List.of(QaPorts.MessageRef.assistant(ANSWER)), Set.of());
        var stamp = access.probe(path);
        assertThat(access.validateLockedDependenciesInTx(path, stamp).state()).isEqualTo(QaPorts.DependencyState.VALID);
        verify(courses, never()).lockAndCheckPublications(any());

        when(content.sentSourcesForAnswers(List.of(ANSWER))).thenReturn(List.of());
        when(content.sentCourseSources(List.of(ANSWER))).thenReturn(List.of(ref));
        when(courses.lockAndCheckPublications(Set.of(identity))).thenReturn(true, false);
        var courseStamp = access.probe(path);
        assertThat(access.validateLockedDependenciesInTx(path, courseStamp).state()).isEqualTo(QaPorts.DependencyState.VALID);
        assertThat(access.validateLockedDependenciesInTx(path, courseStamp).reason()).isEqualTo("COURSE_CONTENT_UNAVAILABLE");
    }

    @Test
    void locksCurrentAndReplayedCourseIdentitiesTogetherIncludingFirstTurn() {
        var first = new SectionRef(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "SECTION_BODY", 1L, "model", "scope", "first");
        var next = new SectionRef(first.courseId(), UUID.randomUUID(), first.sectionId(),
                "SECTION_BODY", 2L, "model", "scope2", "second");
        var initial = new QaPorts.DependencySet(ACTOR, SESSION, List.of(), Set.of()).withCurrentSections(List.of(first));
        var published = new CoursePorts.ActiveCourseIdentity(first.courseId(), first.contentId(), 1L);
        when(courses.lockAndCheckPublications(Set.of(published))).thenReturn(true);
        assertThat(access.validateLockedDependenciesInTx(initial, access.probe(initial)).state())
                .isEqualTo(QaPorts.DependencyState.VALID);
        var follow = dependencies().withCurrentSections(List.of(next));
        when(content.sentCourseSources(List.of(ANSWER))).thenReturn(List.of(first));
        assertThat(access.validateLockedDependenciesInTx(follow, access.probe(follow)).reason())
                .isEqualTo("COURSE_CONTENT_UNAVAILABLE");
        verify(courses).lockAndCheckPublications(Set.of(published,
                new CoursePorts.ActiveCourseIdentity(next.courseId(), next.contentId(), 2L)));
    }

    @Test
    void changedMaterialOrExpiredAttachmentBecomesInvalid() {
        var dependencies = dependencies();
        var stamp = access.probe(dependencies);

        when(materials.openability(List.of(VERSION))).thenReturn(
                Map.of(VERSION, new MaterialSourcePorts.Openable(false, "MATERIAL_VERSION_SUPERSEDED")));
        assertThat(access.validateLockedDependenciesInTx(dependencies, stamp).state())
                .isEqualTo(QaPorts.DependencyState.INVALID);

        when(materials.openability(List.of(VERSION))).thenReturn(
                Map.of(VERSION, new MaterialSourcePorts.Openable(true, null)));
        when(attachments.lockOwned(SESSION, Set.of(ATTACHMENT))).thenReturn(List.of(new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf", "application/pdf", 12, NOW.minusSeconds(100), NOW.minusSeconds(1))));
        assertThat(access.validateLockedDependenciesInTx(dependencies, stamp).state())
                .isEqualTo(QaPorts.DependencyState.INVALID);
    }

    @Test
    void missingNewAttachmentIsIdentifiedSeparatelyFromMissingHistoricalDependencies() throws Exception {
        when(storage.probe("prefix/key")).thenReturn(Optional.empty());
        var selection = new QaPorts.DependencySet(ACTOR, SESSION, List.of(QaPorts.MessageRef.assistant(ANSWER)),
                Set.of(ATTACHMENT), Set.of(ATTACHMENT));

        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment()));
        var newSelection = access.probe(selection);
        assertThat(newSelection.newAttachmentStorageMissing()).isTrue();
        assertThat(newSelection.fingerprint()).doesNotStartWith("missing:");
        var historical = access.probe(dependencies());
        assertThat(historical.newAttachmentStorageMissing()).isFalse();
        assertThat(historical.fingerprint()).startsWith("missing:");
    }

    @Test
    void missingStorageObjectMarksProbeInvalidAndIOExceptionIsUnavailable() throws Exception {
        when(storage.probe("prefix/key")).thenReturn(Optional.empty());
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment()));
        var stamp = access.probe(dependencies());
        verify(tasks).cleanupAttachment(ATTACHMENT, NOW);
        assertThat(stamp.fingerprint()).startsWith("missing:");
        var unchanged = access.validateLockedDependenciesInTx(dependencies(), stamp);
        assertThat(unchanged.state()).isEqualTo(QaPorts.DependencyState.INVALID);
        assertThat(unchanged.reason()).isEqualTo("DEPENDENCY_MISSING");

        // Rebound object after the probe must be detected as changed in the locked snapshot.
        QaAttachmentObjectEntity rebound = new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf", NOW.minusSeconds(10));
        rebound.confirm(12, "b".repeat(64), "application/pdf");
        when(objects.findById(OBJECT)).thenReturn(Optional.of(rebound));
        var changed = access.validateLockedDependenciesInTx(dependencies(), stamp);
        assertThat(changed.state()).isEqualTo(QaPorts.DependencyState.INVALID);
        assertThat(changed.reason()).isEqualTo("DEPENDENCY_CHANGED");

        // The expiry is re-evaluated against locked rows, not inherited from the probe stamp.
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object()));
        when(attachments.lockOwned(SESSION, Set.of(ATTACHMENT))).thenReturn(List.of(new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf", "application/pdf", 12, NOW.minusSeconds(100), NOW)));
        var expired = access.validateLockedDependenciesInTx(dependencies(), stamp);
        assertThat(expired.state()).isEqualTo(QaPorts.DependencyState.INVALID);
        assertThat(expired.reason()).isEqualTo("ATTACHMENT_UNAVAILABLE");

        when(attachments.lockOwned(SESSION, Set.of(ATTACHMENT))).thenReturn(List.of(attachment()));
        assertThat(access.validateLockedDependenciesInTx(dependencies(),
                new QaPorts.ProbeStamp("missing:abc")).state()).isEqualTo(QaPorts.DependencyState.INVALID);

        when(storage.probe("prefix/key")).thenThrow(new IOException("down"));
        assertThatThrownBy(() -> access.probe(dependencies()))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(503));
    }

    @Test
    void objectChangedDuringMissingProbeDoesNotInvalidateReplacement() throws Exception {
        var rebound = new QaAttachmentObjectEntity(OBJECT, "replacement", "application/pdf", NOW);
        rebound.confirm(12, CHECKSUM, "application/pdf");
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(rebound));
        when(storage.probe("prefix/key")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> access.probe(dependencies()))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(503));
        assertThat(attachment.objectMissingAt()).isNull();
        verify(tasks, never()).cleanupAttachment(any(), any());
    }

    @Test
    void objectStillInOssAtEarlierLifecycleCutoffInvalidatesNewAndHistoricalAttachments() throws Exception {
        when(storage.probe("prefix/key")).thenReturn(Optional.of(metadata(NOW)));
        var selection = new QaPorts.DependencySet(ACTOR, SESSION, List.of(QaPorts.MessageRef.assistant(ANSWER)),
                Set.of(ATTACHMENT), Set.of(ATTACHMENT));

        var newSelection = access.validateLockedDependenciesInTx(selection, access.probe(selection));
        var historical = access.validateLockedDependenciesInTx(dependencies(), access.probe(dependencies()));

        assertThat(attachment.expiresAt()).isEqualTo(NOW);
        assertThat(newSelection).isEqualTo(new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID,
                QaPorts.DependencyResult.NEW_ATTACHMENT_UNAVAILABLE));
        assertThat(historical).isEqualTo(new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID,
                "ATTACHMENT_UNAVAILABLE"));
        verify(tasks).cleanupAttachment(ATTACHMENT, NOW);
        verify(storage).probe("prefix/key");
    }

    @Test
    void cachedDeadlineIncludesEarlierOssCutoffEvenIfNextHeadOmitsIt() throws Exception {
        Instant earlier = NOW.plusSeconds(20);
        when(storage.probe("prefix/key"))
                .thenReturn(Optional.of(metadata(earlier)), Optional.of(metadata(null)));
        assertThat(access.validateLockedDependenciesInTx(dependencies(), access.probe(dependencies())).state())
                .isEqualTo(QaPorts.DependencyState.VALID);
        var beforeCutoff = access.probe(dependencies());
        assertThat(attachment.expiresAt()).isEqualTo(earlier);

        var time = new AtomicReference<>(NOW);
        Clock validationClock = mock(Clock.class);
        when(validationClock.instant()).thenAnswer(call -> time.get());
        when(attachments.lockOwned(SESSION, Set.of(ATTACHMENT))).thenAnswer(call -> {
            time.set(earlier);
            return List.of(attachment);
        });
        var atCutoff = new QaDependencyAccess(content, materials, attachments, objects, lifecycle, validationClock, courses);
        assertThat(atCutoff.validateLockedDependenciesInTx(dependencies(), beforeCutoff).state())
                .isEqualTo(QaPorts.DependencyState.INVALID);
        verify(storage, org.mockito.Mockito.times(2)).probe("prefix/key");
    }

    @Test
    void sentButUncitedBasisVersionsAreProbedLockedAndValidated() {
        UUID uncitedVersion = UUID.fromString("00000000-0000-4000-8000-00000000005a");
        UUID previous = UUID.randomUUID();
        var answers = List.of(previous, ANSWER);
        when(content.sentSourcesForAnswers(answers)).thenReturn(List.of(
                source(previous, VERSION), source(ANSWER, VERSION), source(ANSWER, uncitedVersion)));
        var available = new MaterialSourcePorts.Openable(true, null);
        when(materials.openability(List.of(VERSION, uncitedVersion))).thenReturn(
                Map.of(VERSION, available, uncitedVersion, available));

        var dependencies = new QaPorts.DependencySet(ACTOR, SESSION,
                List.of(QaPorts.MessageRef.assistant(previous), QaPorts.MessageRef.user(UUID.randomUUID()),
                        QaPorts.MessageRef.assistant(ANSWER)), Set.of());
        var stamp = access.probe(dependencies);
        var current = List.of(UUID.randomUUID(), MATERIAL);
        access.lockSourcesInTx(stamp, current);
        assertThat(access.validateLockedDependenciesInTx(dependencies, stamp).state())
                .isEqualTo(QaPorts.DependencyState.VALID);

        verify(materials, org.mockito.Mockito.times(2)).openability(List.of(VERSION, uncitedVersion));
        verify(content, org.mockito.Mockito.times(2)).sentSourcesForAnswers(answers);
        verify(content, never()).sentSources(any());
        verify(content, never()).citationsByAnswer(any());
        verify(materials).lockSources(List.copyOf(stamp.historyVersionIds()), current);
    }

    @Test
    void refusesHistoryThatChangedBetweenProbingAndLocking() {
        var path = dependencies();
        var stamp = access.probe(path);
        when(content.sentSourcesForAnswers(List.of(ANSWER))).thenReturn(List.of(source(ANSWER, UUID.randomUUID())));
        access.lockSourcesInTx(stamp, List.of());
        verify(materials).lockSources(List.of(VERSION), List.of());
        var result = access.validateLockedDependenciesInTx(path, stamp);
        assertThat(result.state()).isEqualTo(QaPorts.DependencyState.INVALID);
        assertThat(result.reason()).isEqualTo("DEPENDENCY_CHANGED");
        verify(materials).openability(any());
    }

    @Test
    void materialDependencyFailuresAreUnavailableInsteadOfInvalid() {
        when(materials.openability(List.of(VERSION))).thenThrow(new IllegalStateException("material store down"));
        assertThatThrownBy(() -> access.probe(dependencies()))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(503));

        var stamp = new QaPorts.ProbeStamp("placeholder", false, Set.of(VERSION));
        assertThat(access.validateLockedDependenciesInTx(dependencies(), stamp).state())
                .isEqualTo(QaPorts.DependencyState.UNAVAILABLE);
    }

    @Test
    void attachmentsWithoutMaterialCachedCopyAreStillLockedAndValidated() {
        var withoutAttachments = new QaPorts.DependencySet(ACTOR, SESSION, List.of(QaPorts.MessageRef.user(UUID.randomUUID())), Set.of());
        var stamp = access.probe(withoutAttachments);
        access.lockSourcesInTx(stamp, List.of());
        assertThat(access.validateLockedDependenciesInTx(withoutAttachments, stamp).state())
                .isEqualTo(QaPorts.DependencyState.VALID);
        verify(attachments, never()).findOwned(any(), anyCollection());
    }

    private static QaPorts.CitationRecord source(UUID answer, UUID version) {
        return new QaPorts.CitationRecord(CITATION, answer, MATERIAL, version, FILE, "notes", "notes.pdf", null,
                List.of(new QaPorts.Locator("p=1", null, null)), "AVAILABLE", null);
    }

    private static QaPorts.DependencySet dependencies() {
        return new QaPorts.DependencySet(ACTOR, SESSION, List.of(QaPorts.MessageRef.assistant(ANSWER)), Set.of(ATTACHMENT));
    }

    private static QaAttachmentStorage.ObjectMeta metadata(Instant expiresAt) {
        return new QaAttachmentStorage.ObjectMeta(12, "application/pdf", NOW.minusSeconds(10), expiresAt);
    }

    private static QaAttachmentEntity attachment() {
        return new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf", "application/pdf", 12, NOW.minusSeconds(10), NOW.plusSeconds(3600));
    }

    private static QaAttachmentObjectEntity object() {
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf", NOW.minusSeconds(10));
        object.confirm(12, CHECKSUM, "application/pdf");
        return object;
    }
}
