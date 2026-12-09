package io.github.iy88.project2.account.security;

import io.github.iy88.project2.account.verification.AccountEmailCodes.Purpose;
import io.github.iy88.project2.account.verification.AccountVerificationStore;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;

import io.github.iy88.project2.account.session.AccountSessionService;
import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.ApiSecurity;
import io.github.iy88.project2.http.RequestCorrelation;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AccountLifecycleSecurityControllerTest {
    private static final String ORIGIN = "https://user.example.test";
    private static final String URL = ORIGIN + ":443/api/v1/account";
    private static final String EMAIL = "student@example.test";
    private static final String NEXT = "new@example.test";
    private static final String PASSWORD = "synthetic-test-password";
    private static final Instant EXPIRES = Instant.parse("2026-12-07T13:45:00Z");
    private final AccountLifecycleSecurity lifecycle = mock(AccountLifecycleSecurity.class);
    private final AccountSessionService sessions = mock(AccountSessionService.class);
    private final SessionAccess access = mock(SessionAccess.class);
    private final AccountSessionService.Actor actor = new AccountSessionService.Actor(UUID.randomUUID(), EMAIL, 1);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessionAccess", access);
        var auth = new ApiSecurity(beans.getBeanProvider(SessionAccess.class));
        mvc = MockMvcBuilders.standaloneSetup(new AccountLifecycleSecurityController(lifecycle, sessions, auth))
                .addFilters(new RequestCorrelation()).addInterceptors(auth)
                .setControllerAdvice(new ApiErrorAdvice()).build();
        when(access.resolve("session")).thenReturn(Optional.of(
                new SessionAccess.Identity(actor.accountId(), AccessLevel.STUDENT)));
        when(access.matchesSessionCsrf("session", "session-csrf")).thenReturn(true);
        when(access.matchesEntryCsrf("entry", "entry-csrf")).thenReturn(true);
        when(lifecycle.entryNonce("entry", "entry-csrf")).thenReturn("nonce");
        when(lifecycle.resendAfterSeconds(org.mockito.ArgumentMatchers.any())).thenReturn(60L);
        when(sessions.securityActor("session")).thenReturn(actor);
    }

    @Test
    void resetsRequireEntryAndKeyAndReturnNoContentWithCookieClears() throws Exception {
        var id = UUID.randomUUID();
        String json = """
                {"verificationId":"%s","code":"123456","newPassword":"%s"}
                """.formatted(id, PASSWORD);
        mvc.perform(post(URL + "/password-resets").contentType(MediaType.APPLICATION_JSON).content(json)
                        .header("Origin", ORIGIN)).andExpect(status().isForbidden());
        var request = post(URL + "/password-resets").contentType(MediaType.APPLICATION_JSON).content(json)
                .cookie(new Cookie(SessionAccess.ENTRY_COOKIE, "entry"))
                .header("Origin", ORIGIN).header("X-CSRF-Token", "entry-csrf");
        mvc.perform(request).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("INPUT_INVALID"));
        when(lifecycle.reset("nonce", "127.0.0.1", "req-1", id, "123456", PASSWORD))
                .thenReturn(AccountVerificationStore.Outcome.success());
        mvc.perform(request.header("Idempotency-Key", "req-1").with(req -> {
            req.setRemoteAddr("127.0.0.1");
            return req;
        })).andExpect(status().isNoContent()).andExpect(header().exists("Set-Cookie"))
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test
    void resetsByTheBoundEmailWhenVerificationIdIsOmitted() throws Exception {
        when(lifecycle.reset("nonce", "127.0.0.1", "req-email", null, EMAIL, "123456", PASSWORD))
                .thenReturn(AccountVerificationStore.Outcome.success());

        mvc.perform(resetRequest("""
                {"email":"%s","code":"123456","newPassword":"%s"}
                """.formatted(EMAIL, PASSWORD), "req-email"))
                .andExpect(status().isNoContent());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            """
            "verificationId":"9d2cba7a-ca61-4af6-a0cd-26840a622541","email":"student@example.test",
            """,
            """
            "verificationId":null,"email":"student@example.test",
            """,
            """
            "email":null,
            """
    })
    void rejectsMissingOrCombinedReferencesBeforeCallingReset(String references) throws Exception {
        mvc.perform(resetRequest("{%s\"code\":\"123456\",\"newPassword\":\"%s\"}"
                        .formatted(references, PASSWORD), "req-invalid"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("INPUT_INVALID"));
        verifyNoInteractions(lifecycle);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder resetRequest(
            String body, String key) {
        return post(URL + "/password-resets").contentType(MediaType.APPLICATION_JSON).content(body)
                .cookie(new Cookie(SessionAccess.ENTRY_COOKIE, "entry"))
                .header("Origin", ORIGIN).header("X-CSRF-Token", "entry-csrf")
                .header("Idempotency-Key", key).with(request -> {
                    request.setRemoteAddr("127.0.0.1");
                    return request;
                });
    }

    @Test
    void choosesEntryVsSessionCsrfAndSerializesOldAndNewReferences() throws Exception {
        var id = UUID.randomUUID();
        var other = UUID.randomUUID();
        var reset = new AccountVerificationStore.Outcome(id, null, EXPIRES, null);
        var pair = new AccountVerificationStore.Outcome(id, other, EXPIRES, null);
        when(lifecycle.requestEntry(EMAIL, Purpose.PASSWORD_RESET, "nonce", "127.0.0.1", "key"))
                .thenReturn(reset);
        when(lifecycle.requestEmailChange(actor, NEXT, "127.0.0.1", "key")).thenReturn(pair);
        var endpoint = URL + "/email-verifications";
        mvc.perform(post(endpoint).header("Origin", ORIGIN).header("X-CSRF-Token", "entry-csrf")
                        .header("Idempotency-Key", "key").cookie(new Cookie(SessionAccess.ENTRY_COOKIE, "entry"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"purpose\":\"PASSWORD_RESET\",\"email\":\"" + EMAIL + "\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.requests[0].verificationId").value(id.toString()))
                .andExpect(jsonPath("$.requests[0].side").doesNotExist());
        var request = post(endpoint).header("Origin", ORIGIN).header("Idempotency-Key", "key")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"purpose\":\"EMAIL_CHANGE\",\"email\":\"" + NEXT + "\"}");
        mvc.perform(request).andExpect(status().isUnauthorized());
        mvc.perform(request.cookie(new Cookie(SessionAccess.SESSION_COOKIE, "session"))
                        .header("X-CSRF-Token", "session-csrf"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.requests[0].side").value("OLD"))
                .andExpect(jsonPath("$.requests[1].side").value("NEW"));
    }

    @Test
    void invitationPurposesCannotUseTheA18EmailVerificationEndpoint() throws Exception {
        var endpoint = URL + "/email-verifications";
        for (var purpose : new String[]{"INVITE_TEACHER", "INVITE_ADMIN"}) {
            mvc.perform(post(endpoint).header("Origin", ORIGIN).header("X-CSRF-Token", "entry-csrf")
                            .cookie(new Cookie(SessionAccess.ENTRY_COOKIE, "entry"))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"purpose\":\"" + purpose + "\",\"email\":\"" + EMAIL + "\"}"))
                    .andExpect(status().isUnprocessableContent())
                    .andExpect(jsonPath("$.code").value("INPUT_INVALID"));
        }
    }

    @Test
    void validatesBothAuthenticatedWritesAndReturnsChangedEmail() throws Exception {
        var current = UUID.randomUUID();
        var other = UUID.randomUUID();
        when(lifecycle.changeEmail(actor, NEXT, "key", current, "123456", other, "234567"))
                .thenReturn(AccountVerificationStore.Outcome.success());
        mvc.perform(put(URL + "/password").cookie(new Cookie(SessionAccess.SESSION_COOKIE, "session"))
                        .header("Origin", ORIGIN).header("X-CSRF-Token", "session-csrf")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                        {"currentPassword":"synthetic-original","newPassword":"%s"}
                        """.formatted(PASSWORD)))
                .andExpect(status().isNoContent()).andExpect(header().exists("Set-Cookie"));
        verify(lifecycle).changePassword(actor, "synthetic-original", PASSWORD);
        mvc.perform(put(URL + "/email").cookie(new Cookie(SessionAccess.SESSION_COOKIE, "session"))
                        .header("Origin", ORIGIN).header("X-CSRF-Token", "session-csrf")
                        .header("Idempotency-Key", "key").contentType(MediaType.APPLICATION_JSON).content("""
                        {"newEmail":"%s","oldVerificationId":"%s","oldCode":"123456",
                         "newVerificationId":"%s","newCode":"234567"}
                        """.formatted(NEXT, current, other)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.email").value(NEXT))
                .andExpect(jsonPath("$.accountId").value(actor.accountId().toString()));
    }
}
