package io.github.iy88.project2.qa.web;

import io.github.iy88.project2.runtime.ledger.RecoveryJournal;
import io.github.iy88.project2.core.security.session.SessionAccess.Identity;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.PageRequest;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.qa.QaFailure;
import io.github.iy88.project2.qa.QaSessionService;
import io.github.iy88.project2.qa.QaSessionService.CreateSessionCommand;
import io.github.iy88.project2.qa.QaSessionService.GenerationBase;
import io.github.iy88.project2.qa.QaSessionService.GenerationCommand;
import io.github.iy88.project2.qa.QaViews;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/** HTTP adapters for QA-01, QA-02, QA-04, QA-05, QA-06, QA-07 and QA-13. */
@RestController
@ApiAccess(ApiAccess.Mode.SESSION)
@RequestMapping("/api/v1")
public class QaController {
    private static final String SESSION = "/qa/sessions/{sessionId}";

    private final RecoveryJournal journal;
    private final QaSessionService service;
    private final PaginationLimits paginationLimits;

    public QaController(QaSessionService service, PaginationLimits paginationLimits, RecoveryJournal journal) {
        this.journal = journal;
        this.service = service;
        this.paginationLimits = paginationLimits;
    }

    @PostMapping("/qa/sessions")
    @ResponseStatus(HttpStatus.CREATED)
    QaViews.SessionSnapshot create(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @RequestBody(required = false) CreateSessionRequest body) {
        if (body == null) {
            throw QaFailure.input("origin");
        }
        return service.createSession(identity.accountId(), new CreateSessionCommand(body.origin(),
                body.courseId(), body.sectionId(), body.materialVersionId(),
                body.practiceVersionId(), body.questionIndex()));
    }

    @GetMapping("/qa/sessions")
    QaViews.SessionPage list(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        PageRequest paging = PageRequest.parse(page, size, null, Set.of(), "id", paginationLimits);
        return service.listSessions(identity.accountId(), paging.page(), paging.size());
    }

    @GetMapping(SESSION)
    QaViews.SessionSnapshot get(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID sessionId,
            @RequestParam(required = false) UUID answerVersionId) {
        return service.getSession(identity.accountId(), sessionId, answerVersionId);
    }

    @PostMapping(SESSION + "/generations")
    ResponseEntity<QaViews.GenerationAccepted> generate(
            @RequestAttribute(ApiAccess.IDENTITY) Identity identity, @PathVariable UUID sessionId,
            @RequestBody(required = false) GenerationRequest body) {
        if (body == null) {
            throw QaFailure.input("requestId");
        }
        GenerationBase base = body.base() == null ? null : new GenerationBase(
                body.base().tailAnswerVersionId(), body.base().historyRevision());
        GenerationCommand command = new GenerationCommand(body.requestId(), body.operation(),
                body.text(), body.attachmentIds(), base, body.targetMessageId(),
                toOptions(body.options()));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(service.acceptGeneration(
                identity.accountId(), identity.accessLevel(), sessionId, command));
    }

    @PutMapping(SESSION + "/active-answer")
    QaViews.SessionSnapshot activate(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID sessionId, @RequestBody(required = false) ActiveAnswerRequest body) {
        if (body == null) {
            throw QaFailure.input("answerVersionId");
        }
        return service.activateAnswer(identity.accountId(), sessionId, body.answerVersionId(),
                body.expectedHistoryRevision());
    }

    @DeleteMapping(SESSION)
    ResponseEntity<Void> delete(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID sessionId) {
        QaSessionService.SessionDeletion deletion = service.deleteSession(identity.accountId(),
                sessionId);
        return ResponseEntity.noContent()
                .header("X-Recovery-Operation-Id", deletion.recoveryOperationId().toString())
                .header("X-Recovery-Confirmation", journal.confirmation(deletion.recoveryOperationId()))
                .build();
    }

    @DeleteMapping(SESSION + "/messages/{messageId}")
    QaViews.SessionSnapshot deleteMessage(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID sessionId, @PathVariable UUID messageId,
            @RequestParam(required = false) String expectedHistoryRevision) {
        if (expectedHistoryRevision == null) {
            throw QaFailure.input("expectedHistoryRevision");
        }
        var snapshot = service.deleteMessage(identity.accountId(), sessionId, messageId,
                expectedHistoryRevision);
        if (snapshot.recoveryOperationId() == null) {
            return snapshot;
        }
        return snapshot.withConfirmation(journal.confirmation(snapshot.recoveryOperationId()));
    }

    record CreateSessionRequest(String origin, UUID courseId, UUID sectionId,
            UUID materialVersionId, UUID practiceVersionId, Integer questionIndex) { }

    private static io.github.iy88.project2.qa.QaGenerationOptions.Request toOptions(
            OptionsRequest options) {
        if (options == null) {
            return null;
        }
        io.github.iy88.project2.qa.QaGenerationOptions.ThinkingLevel level = null;
        if (options.thinkingLevel() != null) {
            try {
                level = io.github.iy88.project2.qa.QaGenerationOptions.ThinkingLevel
                        .valueOf(options.thinkingLevel());
            } catch (IllegalArgumentException invalid) {
                throw QaFailure.input("options.thinkingLevel");
            }
        }
        return new io.github.iy88.project2.qa.QaGenerationOptions.Request(
                options.queryRewriteEnabled(), level);
    }

    record GenerationRequest(UUID requestId, String operation, String text,
            List<UUID> attachmentIds, BaseRequest base, UUID targetMessageId,
            OptionsRequest options) { }

    record OptionsRequest(Boolean queryRewriteEnabled, String thinkingLevel) { }

    record BaseRequest(UUID tailAnswerVersionId, String historyRevision) { }

    record ActiveAnswerRequest(UUID answerVersionId, String expectedHistoryRevision) { }
}
