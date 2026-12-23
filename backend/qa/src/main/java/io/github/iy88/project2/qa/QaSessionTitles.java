package io.github.iy88.project2.qa;

import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Only the live first turn can supply a generated conversation title. */
@Service
public class QaSessionTitles {
    public record Request(UUID sessionId, UUID generationId, UUID answerId) { }
    public record Input(Request request, UUID ownerId, UUID questionId, String question, String answer) {
        public Input {
            question = excerpt(question, 320);
            answer = excerpt(answer, 640);
        }
    }

    private final QaRepository repo;
    private final QaPorts.ContentReader reader;

    public QaSessionTitles(QaRepository repo, QaPorts.ContentReader reader) {
        this.repo = repo;
        this.reader = reader;
    }

    @Transactional(readOnly = true)
    public Optional<Input> load(Request request) {
        QaSessionEntity session = repo.findSession(request.sessionId()).orElse(null);
        QaQuestionVersionEntity question = eligible(session, request);
        if (question == null) {
            return Optional.empty();
        }
        String content = reader.readAnswerContent(request.answerId()).content();
        return Optional.of(new Input(request, session.ownerId, question.id,
                question.promptMarkdown, content));
    }

    @Transactional(readOnly = true)
    public boolean current(Input input) {
        var session = repo.findSession(input.request().sessionId()).orElse(null);
        var first = eligible(session, input.request());
        return first != null && first.id.equals(input.questionId());
    }

    @Transactional
    public boolean save(Input input, String generated) {
        String title = clean(generated);
        if (title.isEmpty()) {
            return false;
        }
        var session = repo.findSessionForUpdate(input.request().sessionId()).orElse(null);
        var first = eligible(session, input.request());
        if (first != null && first.id.equals(input.questionId())) {
            session.generatedTitle = title;
            session.titleQuestionId = first.id;
            return true;
        }
        return false;
    }

    private QaQuestionVersionEntity eligible(QaSessionEntity session, Request request) {
        if (session == null || session.deletedAt != null || session.archivedAt != null
                || session.generatedTitle != null) {
            return null;
        }
        var answer = repo.findAnswer(session.id, request.answerId()).orElse(null);
        if (answer == null || answer.deleted() || !"COMPLETED".equals(answer.state)) {
            return null;
        }
        return repo.firstQuestion(session.id)
                .filter(q -> q.parentAnswerId == null && q.id.equals(answer.questionVersionId))
                .orElse(null);
    }

    private static String excerpt(String text, int limit) {
        if (text == null) {
            return "";
        }
        return QaSnapshotAssembler.plainText(text.substring(0,
                text.offsetByCodePoints(0, Math.min(limit, text.codePointCount(0, text.length())))));
    }

    public static String clean(String raw) {
        if (raw == null || raw.isBlank() || raw.strip().lines().count() != 1) {
            return "";
        }
        String title = QaSnapshotAssembler.plainText(raw)
                .replaceFirst("^(?:标题|Title)\\s*[:：]\\s*", "")
                .replaceAll("^[“\"「]+|[”\"」。]+$", "").strip();
        return title.codePointCount(0, title.length()) > 32 || title.contains("://")
                || title.codePoints().anyMatch(Character::isISOControl) ? "" : title;
    }
}
