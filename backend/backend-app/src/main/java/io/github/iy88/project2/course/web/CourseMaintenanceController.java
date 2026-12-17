package io.github.iy88.project2.course.web;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.course.CourseMaintenanceService;
import io.github.iy88.project2.course.CourseViews;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.PaginationLimits;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class CourseMaintenanceController {
    private final CourseMaintenanceService maintenance;
    private final PaginationLimits limits;

    public CourseMaintenanceController(CourseMaintenanceService maintenance, PaginationLimits limits) {
        this.maintenance = maintenance;
        this.limits = limits;
    }

    @GetMapping("/maintenance-items")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.MaintenancePage list(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @RequestParam(required = false) String status, @RequestParam(required = false) String disposition,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return maintenance.list(CourseWebSupport.actor(identity), status, disposition, CourseWebSupport.page(page),
                CourseWebSupport.size(limits, size));
    }

    @GetMapping("/maintenance-items/{itemId}")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.MaintenanceItem get(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID itemId) {
        return maintenance.get(CourseWebSupport.actor(identity), itemId);
    }

    @PostMapping("/maintenance-items/{itemId}/actions")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.MaintenanceItem act(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID itemId, @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody CourseMaintenanceService.ActionInput input) {
        return maintenance.act(CourseWebSupport.actor(identity), itemId, idempotencyKey, input);
    }

    @GetMapping("/maintenance-items/{itemId}/history")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.MaintenanceHistoryPage history(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity, @PathVariable UUID itemId,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return maintenance.history(CourseWebSupport.actor(identity), itemId, CourseWebSupport.page(page),
                CourseWebSupport.size(limits, size));
    }
}
