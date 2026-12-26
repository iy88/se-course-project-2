package io.github.iy88.project2.course.web;

import io.github.iy88.project2.core.security.session.SessionAccess.Identity;
import io.github.iy88.project2.course.MistakeNotebook;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.PaginationLimits;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@ApiAccess(ApiAccess.Mode.SESSION)
public class MistakeController {
    private final MistakeNotebook notebook;
    private final PaginationLimits limits;

    public MistakeController(MistakeNotebook notebook, PaginationLimits limits) {
        this.notebook = notebook;
        this.limits = limits;
    }

    @PutMapping("/me/practice-attempts/{attemptId}/mistakes/{questionIndex}")
    MistakeNotebook.Entry add(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID attemptId, @PathVariable int questionIndex) {
        return notebook.add(identity.accountId(), attemptId, questionIndex);
    }

    @DeleteMapping("/me/mistakes/{mistakeId}")
    Removed remove(@RequestAttribute(ApiAccess.IDENTITY) Identity identity, @PathVariable UUID mistakeId) {
        notebook.remove(identity.accountId(), mistakeId);
        return new Removed(mistakeId);
    }

    @GetMapping("/me/mistakes")
    MistakeNotebook.Page list(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @RequestParam(required = false) UUID versionId, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return notebook.list(identity.accountId(), versionId, CourseWebSupport.page(page), limits.resolve(size));
    }

    record Removed(UUID mistakeId) { }
}
