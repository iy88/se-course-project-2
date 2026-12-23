package io.github.iy88.project2.qa;

import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class QaActivityReader implements QaPorts.QuestionActivityReader {
    private final QaRepository repo;

    public QaActivityReader(QaRepository repo) {
        this.repo = repo;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<QaPorts.QuestionActivity> readByEventId(UUID eventId) {
        if (eventId == null) {
            return Optional.empty();
        }
        return repo.activityByEventId(eventId).map(QaQuestionActivityEntity::view);
    }
}
