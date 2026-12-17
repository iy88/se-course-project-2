package io.github.iy88.project2.notification.web;

import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.ApiSecurity;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.http.RequestCorrelation;
import io.github.iy88.project2.notification.NotificationFailure;
import io.github.iy88.project2.notification.NotificationQueryService;
import io.github.iy88.project2.notification.NotificationViews;

import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class NotificationHttpTest {
    private static final String ORIGIN = "https://admin.example.test";
    private static final String WRITE_ORIGIN = ORIGIN + ":443";
    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final UUID COURSE_ITEM = UUID.randomUUID();
    private static final UUID FEEDBACK = UUID.randomUUID();
    private static final UUID TRANSFER = UUID.randomUUID();
    private static final UUID NOTIFICATION = UUID.randomUUID();

    private final SessionAccess sessions = mock(SessionAccess.class);
    private final NotificationQueryService queries = mock(NotificationQueryService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessions", sessions);
        mvc = MockMvcBuilders.standaloneSetup(new NotificationController(queries, new PaginationLimits(100)))
                .setControllerAdvice(new NotificationErrorAdvice(), new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(beans.getBeanProvider(SessionAccess.class)))
                .addFilters(new RequestCorrelation())
                .build();
        when(sessions.resolve("session")).thenReturn(Optional.of(
                new SessionAccess.Identity(ACCOUNT, AccessLevel.STUDENT)));
        when(sessions.resolve("disabled")).thenReturn(Optional.empty());
        when(sessions.matchesSessionCsrf("session", "csrf")).thenReturn(true);
    }

    @Test
    void requiresSessionAndScopesToTheCurrentAccountWithSharedPagingDefaults() throws Exception {
        when(queries.list(ACCOUNT, false, 1, 20)).thenReturn(new NotificationViews.SiteNotificationPage(
                List.of(), 0, 1, 20));
        mvc.perform(get("/api/v1/notifications"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
        mvc.perform(get("/api/v1/notifications").cookie(session("disabled")))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/notifications").cookie(session("session")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.total").value(0));

        mvc.perform(get("/api/v1/notifications").cookie(session("session"))
                        .param("page", "0").param("size", "20"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/api/v1/notifications").cookie(session("session")).param("size", "101"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/notifications").cookie(session("session")).param("unreadOnly", "maybe"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void serializesNotificationFieldsAndHidesInapplicableOptionalFields() throws Exception {
        Instant createdAt = Instant.parse("2026-12-04T12:00:00Z");
        var transferItem = new NotificationViews.SiteNotification(NOTIFICATION,
                "COURSE_MAINTENANCE_ITEM", COURSE_ITEM, "COURSE_TRANSFER_REQUESTED", TRANSFER, null,
                "收到课程维护事项移交请求", "收到课程维护事项移交请求", createdAt, false, null);
        var feedbackItem = new NotificationViews.SiteNotification(UUID.randomUUID(),
                "FEEDBACK", FEEDBACK, "FEEDBACK_REPLIED", null, FEEDBACK,
                "你的反馈已回复", "你的反馈已回复", createdAt, true, createdAt.plusSeconds(60));
        when(queries.list(ACCOUNT, true, 2, 10)).thenReturn(new NotificationViews.SiteNotificationPage(
                List.of(transferItem, feedbackItem), 2, 2, 10));

        mvc.perform(get("/api/v1/notifications").cookie(session("session"))
                        .param("page", "2").param("size", "10").param("unreadOnly", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].transferId").value(TRANSFER.toString()))
                .andExpect(jsonPath("$.items[0].feedbackId").doesNotExist())
                .andExpect(jsonPath("$.items[0].reason").value("收到课程维护事项移交请求"))
                .andExpect(jsonPath("$.items[0].read").value(false))
                .andExpect(jsonPath("$.items[0].readAt").value((Object) null))
                .andExpect(jsonPath("$.items[1].feedbackId").value(FEEDBACK.toString()))
                .andExpect(jsonPath("$.items[1].transferId").doesNotExist())
                .andExpect(jsonPath("$.items[1].read").value(true));
    }

    @Test
    void unreadCountAndReadWriteFollowSessionAndCsrfRules() throws Exception {
        Instant readAt = Instant.parse("2026-12-04T12:05:00Z");
        when(queries.unreadCount(ACCOUNT)).thenReturn(new NotificationViews.SiteNotificationUnread(3));
        when(queries.markRead(ACCOUNT, NOTIFICATION)).thenReturn(
                new NotificationViews.SiteNotificationRead(NOTIFICATION, readAt));

        mvc.perform(get("/api/v1/notifications/unread-count").cookie(session("session")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.unreadCount").value(3));
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/notifications/" + NOTIFICATION + "/read")
                        .cookie(session("session")).header("Origin", ORIGIN))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/notifications/" + NOTIFICATION + "/read")
                        .cookie(session("session")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notificationId").value(NOTIFICATION.toString()))
                .andExpect(jsonPath("$.readAt").value(readAt.toString()));
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/notifications/not-a-uuid/read")
                        .cookie(session("session")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void nonOwnerOrMissingNotificationAndUnavailableStorageUseSharedErrorEnvelope() throws Exception {
        when(queries.markRead(ACCOUNT, NOTIFICATION)).thenThrow(NotificationFailure.notFound());
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/notifications/" + NOTIFICATION + "/read")
                        .cookie(session("session")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOTIFICATION_NOT_FOUND"));
        when(queries.list(any(), anyBoolean(), anyInt(), anyInt()))
                .thenThrow(new DataAccessResourceFailureException("hidden"));
        mvc.perform(get("/api/v1/notifications").cookie(session("session")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("NOTIFICATION_UNAVAILABLE"))
                .andExpect(jsonPath("$.message", not(org.hamcrest.Matchers.containsString("hidden"))));
    }

    private static Cookie session(String token) {
        return new Cookie(SessionAccess.SESSION_COOKIE, token);
    }
}
