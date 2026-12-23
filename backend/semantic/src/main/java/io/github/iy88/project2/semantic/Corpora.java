package io.github.iy88.project2.semantic;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface Corpora extends JpaRepository<Corpus, String> {
    @Modifying
    @Query(value = "insert into semantic_corpus(model_generation) values (?1) on conflict do nothing", nativeQuery = true)
    void initialize(String generation);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Corpus c where c.modelGeneration=?1")
    Corpus lock(String generation);
}
