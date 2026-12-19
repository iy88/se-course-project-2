package io.github.iy88.project2.notification.web;

import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.PageRequest;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.notification.NotificationQueryService;
import io.github.iy88.project2.notification.NotificationViews;

import java.util.Set;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** HTTP adapters for NT-01 to NT-03; the server always scopes rows to the session account. */
@RestController
@ApiAccess(ApiAccess.Mode.SESSION)
@RequestMapping("/api/v1/notifications")
public class NotificationController {
    private final NotificationQueryService queries;
    private final PaginationLimits limits;

    public NotificationController(NotificationQueryService queries, PaginationLimits limits) {
        this.queries = queries;
        this.limits = limits;
    }

    @GetMapping
    NotificationViews.SiteNotificationPage list(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
            @RequestParam(required = false) Boolean unreadOnly) {
        PageRequest paging = PageRequest.parse(page, size, null, Set.of(), "notificationId", limits);
        return queries.list(identity.accountId(), Boolean.TRUE.equals(unreadOnly), paging.page(), paging.size());
    }

    @GetMapping("/unread-count")
    NotificationViews.SiteNotificationUnread unreadCount(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity) {
        return queries.unreadCount(identity.accountId());
    }

    @PostMapping("/{notificationId}/read")
    NotificationViews.SiteNotificationRead markRead(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID notificationId) {
        return queries.markRead(identity.accountId(), notificationId);
    }
}
