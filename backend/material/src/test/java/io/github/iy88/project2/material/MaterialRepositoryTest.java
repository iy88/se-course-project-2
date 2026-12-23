package io.github.iy88.project2.material;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.material.access.MaterialOpenFactEntity;
import io.github.iy88.project2.material.access.MaterialOpenFactRepository;
import io.github.iy88.project2.material.access.MaterialOpenFeedHeadEntity;
import io.github.iy88.project2.material.access.MaterialOpenFeedHeadRepository;
import io.github.iy88.project2.material.audit.MaterialChangeLogEntity;
import io.github.iy88.project2.material.audit.MaterialChangeLogRepository;
import io.github.iy88.project2.material.audit.MaterialChangeType;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionRepository;
import io.github.iy88.project2.material.kernel.MaterialAccounts;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.kernel.PageQuery;
import io.github.iy88.project2.material.review.MaterialFeedbackRevisionEntity;
import io.github.iy88.project2.material.review.MaterialFeedbackRevisionRepository;
import io.github.iy88.project2.material.review.MaterialReviewEntity;
import io.github.iy88.project2.material.review.MaterialReviewRepository;
import io.github.iy88.project2.material.takedown.MaterialTakedownEntity;
import io.github.iy88.project2.material.takedown.MaterialTakedownRepository;
import io.github.iy88.project2.material.upload.MaterialCleanups;
import io.github.iy88.project2.material.upload.MaterialObjectEntity;
import io.github.iy88.project2.material.upload.MaterialObjectRepository;
import io.github.iy88.project2.material.upload.MaterialObjectStorage;
import io.github.iy88.project2.material.upload.MaterialUploadTicketEntity;
import io.github.iy88.project2.material.upload.MaterialUploadTicketRepository;
import io.github.iy88.project2.material.version.MaterialActivationFact;
import io.github.iy88.project2.material.version.MaterialCreateRequestEntity;
import io.github.iy88.project2.material.version.MaterialCreateRequestKey;
import io.github.iy88.project2.material.version.MaterialCreateRequestRepository;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Repository queries and small material helpers kept reachable without a database. */
class MaterialRepositoryTest {
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");
    private final EntityManager em = mock(EntityManager.class);
    private final UUID id = UUID.randomUUID();

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void queries() {
        when(em.createQuery(anyString(), any(Class.class))).thenAnswer(invocation -> query(List.of(), null));
        when(em.createQuery(anyString())).thenAnswer(invocation -> query(List.of(), null));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private TypedQuery query(Object list, Object single) {
        TypedQuery query = mock(TypedQuery.class);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.setFirstResult(anyInt())).thenReturn(query);
        when(query.setMaxResults(anyInt())).thenReturn(query);
        when(query.setLockMode(any(LockModeType.class))).thenReturn(query);
        when(query.getResultList()).thenReturn(list instanceof List ? (List) list : List.of());
        when(query.getSingleResult()).thenReturn(single);
        return query;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void stubQuery(Object list, Object single) {
        when(em.createQuery(anyString(), any(Class.class)))
                .thenAnswer(invocation -> query(list, single));
    }

    @Test
    void versionQueriesHandleEmptyAndKeywordFilters() {
        MaterialVersionRepository repository = new MaterialVersionRepository(em);
        MaterialVersionEntity version = new MaterialVersionEntity(id, UUID.randomUUID(), 2, "v2", id, NOW);
        stubQuery(List.of(version), null);
        assertTrue(repository.find(id, false).isEmpty());
        when(em.find(MaterialVersionEntity.class, id, LockModeType.NONE)).thenReturn(version);
        when(em.find(MaterialVersionEntity.class, id, LockModeType.PESSIMISTIC_WRITE)).thenReturn(version);
        assertEquals(version, repository.require(id, false));
        assertEquals(version, repository.find(id, true).orElseThrow());
        assertEquals(List.of(version), repository.byMaterial(id));
        assertEquals(version, repository.available(id, true).orElseThrow());
        assertEquals(version, repository.candidate(id, true).orElseThrow());
        assertEquals(version, repository.editing(id).orElseThrow());

        stubQuery(List.of(), 5);
        assertEquals(6, repository.nextVersionNo(id));
        stubQuery(List.of(version), null);
        assertEquals(1, repository.nextVersionNo(id));
        assertEquals(List.of(), repository.availableByMaterialIds(List.of()));
        assertEquals(List.of(version), repository.availableByMaterialIds(List.of(id)));
        assertEquals(List.of(version), repository.lockAvailableByMaterialIds(List.of(id)));
        verify(em, org.mockito.Mockito.times(3)).refresh(version, LockModeType.PESSIMISTIC_WRITE);
        assertEquals(List.of(), repository.lockAvailableByMaterialIds(List.of()));
    }

    @Test
    void managedAndReviewQueueQueriesCoverFilterBranches() {
        MaterialVersionRepository repository = new MaterialVersionRepository(em);
        PageQuery page = new PageQuery(2, 10);
        Object[] row = {new Object(), new Object()};
        stubQuery(List.of(row), 0L);
        repository.latestManaged(id, false, null, null, page);
        repository.latestManaged(id, true, "name", MaterialVersionStatus.AVAILABLE, page);
        repository.countManaged(id, false, null, null);
        repository.countManaged(id, true, "name", MaterialVersionStatus.PENDING_REVIEW);
        repository.reviewQueue(null, null, page);
        repository.reviewQueue("name", MaterialVersionStatus.PENDING_REVIEW, page);
        repository.countReviewQueue(null, null);
        repository.countReviewQueue("name", MaterialVersionStatus.PENDING_REVIEW);
        verify(em, org.mockito.Mockito.atLeastOnce()).createQuery(anyString(), eq(Object[].class));
    }

    @Test
    void fileAndMaterialRepositoriesExposeQueriesAndPersistence() {
        MaterialFileRepository files = new MaterialFileRepository(em);
        MaterialRepository materials = new MaterialRepository(em);
        MaterialFileEntity file = new MaterialFileEntity(id, UUID.randomUUID(), UUID.randomUUID(), "a.pdf",
                "application/pdf", 10, NOW);
        MaterialEntity material = new MaterialEntity(id, "Notes", id, NOW);
        when(em.find(MaterialFileEntity.class, id, LockModeType.NONE)).thenReturn(file);
        when(em.find(MaterialEntity.class, id, LockModeType.NONE)).thenReturn(material);
        when(em.find(MaterialEntity.class, id, LockModeType.PESSIMISTIC_WRITE)).thenReturn(material);
        assertEquals(file, files.require(id, false));
        assertEquals(material, materials.require(id, false));
        assertEquals(material, materials.find(id, true).orElseThrow());
        assertTrue(files.find(UUID.randomUUID(), false).isEmpty());
        assertTrue(materials.find(UUID.randomUUID(), false).isEmpty());
        files.persist(file);
        materials.persist(material);
        verify(em).persist(file);
        verify(em).persist(material);
        stubQuery(List.of(file), 0L);
        assertEquals(List.of(file), files.byVersion(id));
        assertEquals(file, files.active(id, true).orElseThrow());
        MaterialActivationFact fact = new MaterialActivationFact(id, "Notes", 3, false, id,
                UUID.randomUUID(), "fp", UUID.randomUUID(), UUID.randomUUID(), "application/pdf");
        stubQuery(List.of(fact), null);
        assertEquals(List.of(), files.activationFacts(List.of()));
        assertEquals(List.of(fact), files.activationFacts(List.of(id)));
        stubQuery(List.of(file), 0L);
        assertEquals(1, files.picker(id, false, null, 0, 10).size());
        assertEquals(1, files.picker(id, true, "name", 0, 10).size());
        assertEquals(0L, files.countPicker(id, false, null));
        assertEquals(0L, files.countPicker(id, true, "name"));
        stubQuery(List.of(file.versionId()), null);
        assertEquals(List.of(file.versionId()), files.extractionMissing(4));
        stubQuery(List.of(), null);
        assertEquals(List.of(), materials.byIds(List.of(id)));
        assertEquals(List.of(), materials.lockByIds(List.of()));
        stubQuery(List.of(material), null);
        assertEquals(List.of(material), materials.lockByIds(List.of(id)));
        materials.refreshLocked(List.of(material));
        verify(em, org.mockito.Mockito.times(2)).refresh(material, LockModeType.PESSIMISTIC_WRITE);
    }

    @Test
    void extractionRepositoriesReadWriteAndQueue() {
        MaterialExtractionRepository extractions = new MaterialExtractionRepository(em);
        MaterialExtractionBlockRepository blocks = new MaterialExtractionBlockRepository(em);
        MaterialExtractionEntity extraction = new MaterialExtractionEntity(id, UUID.randomUUID(), UUID.randomUUID(),
                "fp", 0, NOW);
        MaterialExtractionBlockEntity block = new MaterialExtractionBlockEntity(id, 1, "PAGE", "p=1",
                UUID.randomUUID(), UUID.randomUUID(), "text");
        when(em.find(MaterialExtractionEntity.class, id, LockModeType.NONE)).thenReturn(extraction);
        assertEquals(extraction, extractions.find(id, false).orElseThrow());
        assertTrue(extractions.find(UUID.randomUUID(), false).isEmpty());
        extractions.persist(extraction);
        verify(em).persist(extraction);
        stubQuery(List.of(extraction), null);
        assertEquals(extraction, extractions.latest(id).orElseThrow());
        assertEquals(extraction, extractions.attempt(id, 0).orElseThrow());
        assertEquals(extraction, extractions.attemptLocked(id, 0).orElseThrow());
        assertEquals(List.of(extraction), extractions.byVersion(id));
        assertEquals(List.of(extraction), extractions.waiting(NOW, 4));
        assertEquals(List.of(extraction), extractions.recoverable(NOW, NOW.minusSeconds(120), 4));
        stubQuery(List.of(block), null);
        assertEquals(List.of(block), blocks.byExtraction(id));
        blocks.persist(block);
        verify(em).persist(block);
        blocks.deleteByExtraction(id);
        verify(em).createQuery(anyString());
    }

    @Test
    void openFactRepositoriesReadCommittedFactsAndFeedHead() {
        MaterialOpenFactRepository facts = new MaterialOpenFactRepository(em);
        MaterialOpenFeedHeadRepository heads = new MaterialOpenFeedHeadRepository(em);
        MaterialOpenFactEntity fact = new MaterialOpenFactEntity(UUID.randomUUID(), UUID.randomUUID(), id,
                "STUDENT", true, NOW, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "DIRECT_LINK",
                null, null, null, 3, "digest");
        MaterialOpenFeedHeadEntity head = feedHead();
        when(em.find(MaterialOpenFeedHeadEntity.class, (short) 1, LockModeType.PESSIMISTIC_WRITE)).thenReturn(head);
        assertEquals(head, heads.lock());
        assertEquals(0, head.id());
        assertEquals(0, head.lastSeq());
        assertEquals(1, head.nextSeq());
        assertEquals(1, head.lastSeq());
        stubQuery(List.of(fact), null);
        assertEquals(fact, facts.byActorAndVisit(id, UUID.randomUUID(), true).orElseThrow());
        assertTrue(facts.readCommitted(0, 5).size() == 1);
        facts.persist(fact);
        verify(em).persist(fact);
        when(em.find(MaterialOpenFeedHeadEntity.class, (short) 1, LockModeType.PESSIMISTIC_WRITE)).thenReturn(null);
        assertThrows(IllegalStateException.class, heads::lock);
    }

    @Test
    void takedownReviewFeedbackAndTicketRepositories() {
        MaterialTakedownRepository takedowns = new MaterialTakedownRepository(em);
        MaterialReviewRepository reviews = new MaterialReviewRepository(em);
        MaterialFeedbackRevisionRepository revisions = new MaterialFeedbackRevisionRepository(em);
        MaterialUploadTicketRepository tickets = new MaterialUploadTicketRepository(em);
        MaterialTakedownEntity takedown = new MaterialTakedownEntity(id, UUID.randomUUID(), UUID.randomUUID(), id,
                "reason", NOW);
        MaterialReviewEntity review = new MaterialReviewEntity(id, UUID.randomUUID(),
                io.github.iy88.project2.material.kernel.MaterialReviewDecision.APPROVED, "reason", "visible",
                id, "ADMIN", NOW);
        MaterialFeedbackRevisionEntity revision = new MaterialFeedbackRevisionEntity(id, UUID.randomUUID(),
                UUID.randomUUID(), 1);
        MaterialUploadTicketEntity ticket = new MaterialUploadTicketEntity(id, UUID.randomUUID(), id,
                UUID.randomUUID(), UUID.randomUUID(), "a.pdf", 10, "application/pdf", "SHA-256", "abc",
                NOW.plusSeconds(60), NOW);
        when(em.find(MaterialTakedownEntity.class, id, LockModeType.NONE)).thenReturn(takedown);
        when(em.find(MaterialReviewEntity.class, id, LockModeType.NONE)).thenReturn(review);
        when(em.find(MaterialFeedbackRevisionEntity.class, id)).thenReturn(revision);
        when(em.find(MaterialUploadTicketEntity.class, id, LockModeType.NONE)).thenReturn(ticket);
        assertEquals(takedown, takedowns.require(id, false));
        assertThrows(MaterialFailure.class, () -> takedowns.require(UUID.randomUUID(), false));
        takedowns.persist(takedown);
        stubQuery(List.of(takedown), null);
        assertEquals(takedown, takedowns.open(UUID.randomUUID()).orElseThrow());
        assertEquals(List.of(takedown), takedowns.byMaterial(id));
        stubQuery(List.of(review), null);
        assertEquals(review, reviews.byVersion(id).orElseThrow());
        reviews.persist(review);
        stubQuery(List.of(), null);
        assertTrue(reviews.byVersion(id).isEmpty());
        stubQuery(List.of(revision), 3);
        assertTrue(revisions.byCandidate(id).isPresent());
        assertEquals(revision, revisions.latest(id, id).orElseThrow());
        assertEquals(4, revisions.nextSubmissionOrder(id, id));
        stubQuery(List.of(), null);
        assertEquals(1, revisions.nextSubmissionOrder(id, id));
        revisions.persist(revision);
        when(em.contains(revision)).thenReturn(true);
        revisions.remove(revision);
        verify(em).remove(revision);
        when(em.contains(revision)).thenReturn(false);
        when(em.merge(revision)).thenReturn(revision);
        revisions.remove(revision);
        verify(em).merge(revision);
        assertEquals(ticket, tickets.find(id, false).orElseThrow());
        tickets.persist(ticket);
        verify(em).persist(ticket);
    }

    @Test
    void objectAuditCreateRequestAndCleanupRepositories() throws IOException {
        MaterialObjectRepository objects = new MaterialObjectRepository(em);
        MaterialObjectStorage storage = mock(MaterialObjectStorage.class);
        MaterialObjectEntity object = new MaterialObjectEntity(id, "key", "application/pdf", NOW);
        object.cleanupPending();
        when(em.find(MaterialObjectEntity.class, id, LockModeType.NONE)).thenReturn(object);
        assertEquals(object, objects.find(id, false).orElseThrow());
        objects.persist(object);
        stubQuery(List.of(object), null);
        assertEquals(List.of(object), objects.cleanupPending(NOW, NOW.minusSeconds(120), 3));
        MaterialCleanups cleanups = new MaterialCleanups(objects, new MaterialExtractionRepository(em), storage);
        when(em.find(MaterialObjectEntity.class, id, LockModeType.PESSIMISTIC_WRITE)).thenReturn(object);
        var deletion = cleanups.claim(id, "key", NOW).orElseThrow();
        cleanups.delete(deletion);
        verify(storage).delete("key");
        assertTrue(cleanups.markDeleted(deletion, NOW));
        assertEquals("DELETED", object.objectStatus());
        assertFalse(cleanups.markDeleted(new MaterialCleanups.Deletion(UUID.randomUUID(), "key", false, false), NOW));
        object.deleted();
        assertFalse(cleanups.markDeleted(deletion, NOW));

        MaterialChangeLogRepository changes = new MaterialChangeLogRepository(em);
        MaterialChangeLogEntity log = new MaterialChangeLogEntity(UUID.randomUUID(), id,
                MaterialChangeType.MAINTAINER_CHANGED, id, "ADMIN", "before", "after", "reason", NOW);
        changes.persist(log);
        verify(em).persist(log);
        stubQuery(List.of(), 2L);
        assertEquals(2L, changes.count(id));

        MaterialCreateRequestRepository requests = new MaterialCreateRequestRepository(em);
        UUID requestId = UUID.randomUUID();
        MaterialCreateRequestKey key = new MaterialCreateRequestKey(id, requestId);
        MaterialCreateRequestEntity request = new MaterialCreateRequestEntity(id, requestId, "digest",
                UUID.randomUUID(), UUID.randomUUID(), NOW);
        when(em.find(MaterialCreateRequestEntity.class, key)).thenReturn(request);
        assertTrue(requests.find(id, requestId).isPresent());
        requests.persist(request);
        verify(em).persist(request);
    }

    private static MaterialOpenFeedHeadEntity feedHead() {
        try {
            var constructor = MaterialOpenFeedHeadEntity.class.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Test
    void queryValueAndKeyHelpersCoverBoundaries() {
        assertEquals(0, new PageQuery(1, 10).offset());
        assertEquals(20, new PageQuery(3, 10).offset());
        assertEquals(1, new PageQuery(1, 10).result(List.of(), 0).page());
        assertEquals(7, PageQuery.of(null, null, 7, 100).size());
        assertEquals(7, PageQuery.of(2, 7, 20, 100).size());
        assertThrows(MaterialFailure.class, () -> PageQuery.of(1, 0, 20, 100));
        assertThrows(MaterialFailure.class, () -> PageQuery.of(1, 101, 20, 100));
        assertThrows(MaterialFailure.class, () -> PageQuery.of(0, 20, 20, 100));
        MaterialCreateRequestKey first = new MaterialCreateRequestKey(id, id);
        MaterialCreateRequestKey same = new MaterialCreateRequestKey(id, id);
        MaterialCreateRequestKey other = new MaterialCreateRequestKey(id, UUID.randomUUID());
        assertTrue(first.equals(first));
        assertEquals(first, same);
        assertEquals(first.hashCode(), same.hashCode());
        assertFalse(first.equals(other));
        assertFalse(first.equals("other"));
        MaterialAccounts accounts = new MaterialAccounts() {
            @Override
            public Map<UUID, String> displayNames(java.util.Collection<UUID> ids) {
                return Map.of(id, "Name");
            }

            @Override
            public boolean eligibleMaintainer(UUID accountId) {
                return true;
            }
        };
        assertEquals("Name", accounts.summary(id).displayName());
        assertEquals(null, accounts.summary(null));
        assertEquals("", new MaterialAccounts() {
            @Override
            public Map<UUID, String> displayNames(java.util.Collection<UUID> ids) {
                return Map.of();
            }

            @Override
            public boolean eligibleMaintainer(UUID accountId) {
                return false;
            }
        }.summary(id).displayName());
        MaterialEntity material = new MaterialEntity(id, "Name", id, NOW);
        assertEquals(id, material.id());
        assertEquals(false, material.restrictNewBinding());
        material.restrict(true);
        assertTrue(material.restrictNewBinding());
    }
}
