package io.github.iy88.project2.account.session;

import io.github.iy88.project2.account.testsupport.RuntimeTestProperties;

import io.github.iy88.project2.account.testsupport.SessionTestFixture;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountIdentity;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;

import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.ApiSecurity;
import io.github.iy88.project2.http.RequestCorrelation;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class AccountSessionIT {
    static final String ORIGIN = "https://user.example.test";
    static final String ACCOUNT_URL = ORIGIN + ":443/api/v1/account";
    static final String SESSION_URL = ACCOUNT_URL + "/session";
    static final String ENTRY_URL = ACCOUNT_URL + "/entry-context";
    static final String ADMIN_URL = ORIGIN + ":443/api/v1/session-test/admin";
    private static final String EMAIL = "student@example.test";
    private static final String PASSWORD = "synthetic-test-only";
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void issuedSessionHasCorrectCookiesRenewsAndRevokesEvenDuringCacheDeleteFailure() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var redis = spy(fixture.redis);
            assertCacheWriteAfterCommit(fixture, redis);
            MockMvc mvc = build(fixture, redis, account(fixture.id, AccessLevel.STUDENT));
            var login = login(mvc, entry(mvc)).andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.role").value("STUDENT"))
                    .andExpect(jsonPath("$.session.issuedAt").isString())
                    .andExpect(jsonPath("$.credentialVersion").doesNotExist())
                    .andReturn().getResponse();
            String token = cookieValue(login, SessionAccess.SESSION_COOKIE, true);
            String csrf = cookieValue(login, SessionAccess.CSRF_COOKIE, false);
            assertThat(login.getHeaders("Set-Cookie")).anyMatch(cookie -> cookie.startsWith(SessionAccess.ENTRY_COOKIE
                    + "=;") && cookie.contains("Max-Age=0"));
            var session = new Cookie(SessionAccess.SESSION_COOKIE, token);
            var before = json.readTree(login.getContentAsByteArray()).at("/session/idleExpiresAt").asText();
            fixture.clock.tick(Duration.ofSeconds(61));
            var recovered = mvc.perform(get(SESSION_URL).cookie(session))
                    .andExpect(status().isOk()).andReturn().getResponse();
            assertThat(Instant.parse(json.readTree(recovered.getContentAsByteArray()).at("/session/idleExpiresAt")
                    .asText())).isEqualTo(Instant.parse(before).plusSeconds(61));
            mvc.perform(get(ADMIN_URL).cookie(session)).andExpect(status().isForbidden());
            csrfAndLogout(fixture, mvc, redis, session, csrf);

            var now = fixture.clock.instant();
            String digest = EntryTokenCodec.digest("concurrent-revocation");
            var tx = new TransactionTemplate(fixture.transactions());
            tx.executeWithoutResult(status -> fixture.guards().insert(new SessionGuardEntity(UUID.randomUUID(),
                    fixture.id, digest, EntryTokenCodec.digest("concurrent-csrf"), 1, now,
                    now.plusSeconds(3600))));
            var start = new CountDownLatch(1);
            try (var pool = Executors.newFixedThreadPool(2)) {
                var first = pool.submit(() -> {
                    start.await();
                    tx.executeWithoutResult(status -> fixture.guards().revoke(digest, now));
                    return null;
                });
                var second = pool.submit(() -> {
                    start.await();
                    tx.executeWithoutResult(status -> fixture.guards().revoke(digest, now));
                    return null;
                });
                start.countDown();
                first.get(10, TimeUnit.SECONDS);
                second.get(10, TimeUnit.SECONDS);
            }
            assertThat(fixture.count("session_revocation")).isEqualTo(2);
        }
    }

    @Test
    void sharesLoginStateAcrossIndependentSpringContextsAndRevokesFromPeer() throws Exception {
        try (var fixture = new SessionTestFixture(); var peer = peerContext(fixture)) {
            assertThat(peer.getBean(SessionGuardStore.class)).isNotSameAs(fixture.guards());
            assertThat(peer.getBean(PlatformTransactionManager.class)).isNotSameAs(fixture.transactions());
            assertThat(peer.getBean(PGSimpleDataSource.class)).isNotSameAs(fixture.bean(PGSimpleDataSource.class));

            var mvcA = build(fixture, fixture.redis, account(fixture.id, AccessLevel.STUDENT));
            var serviceB = new AccountSessionService(account(fixture.id, AccessLevel.STUDENT),
                    peer.getBean(SessionGuardStore.class), fixture.redis, fixture.settings(),
                    AccountRateLimitSettings.from(RuntimeTestProperties.environment()),
                    peer.getBean(PlatformTransactionManager.class));
            var mvcB = build(serviceB);

            var login = login(mvcA, entry(mvcA)).andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.role").value("STUDENT"))
                    .andExpect(jsonPath("$.session.issuedAt").isString())
                    .andExpect(jsonPath("$.credentialVersion").doesNotExist())
                    .andReturn().getResponse();
            String token = cookieValue(login, SessionAccess.SESSION_COOKIE, true);
            assertThat(cookieValue(login, SessionAccess.CSRF_COOKIE, false)).isNotBlank();
            assertThat(login.getHeaders("Set-Cookie")).anyMatch(cookie -> cookie.startsWith(SessionAccess.ENTRY_COOKIE
                    + "=;") && cookie.contains("Max-Age=0"));
            var session = new Cookie(SessionAccess.SESSION_COOKIE, token);
            var issuedAt = json.readTree(login.getContentAsByteArray()).at("/session/issuedAt").asText();

            mvcB.perform(get(SESSION_URL).cookie(session))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.role").value("STUDENT"))
                    .andExpect(jsonPath("$.session.issuedAt").value(issuedAt));
            var logout = mvcB.perform(delete(SESSION_URL).cookie(session).header("Origin", ORIGIN))
                    .andExpect(status().isNoContent()).andReturn().getResponse();
            assertThat(logout.getHeaders("Set-Cookie")).hasSize(2).allMatch(value -> value.contains("Max-Age=0"));
            assertThat(fixture.count("session_revocation")).isEqualTo(1);

            mvcA.perform(get(SESSION_URL).cookie(session)).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));

            // Restore a stale Redis projection to prove PostgreSQL revocation is authoritative across contexts.
            String digest = EntryTokenCodec.digest(token);
            UUID sessionId = fixture.jdbc().queryForObject(
                    "SELECT session_id FROM public.session_guard WHERE token_digest = ?", UUID.class, digest);
            fixture.redis.write(digest, new SessionRedis.Activity(sessionId, fixture.clock.instant()), 60_000);
            mvcA.perform(get(SESSION_URL).cookie(session)).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
            mvcB.perform(get(SESSION_URL).cookie(session)).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
            assertThat(fixture.count("session_revocation")).isEqualTo(1);
        }
    }

    private static void assertCacheWriteAfterCommit(SessionTestFixture fixture, SessionRedis redis) {
        doAnswer(call -> {
            assertThat(fixture.count("session_guard")).isEqualTo(1);
            return call.callRealMethod();
        }).when(redis).write(anyString(), any(), anyLong());
    }

    private static void csrfAndLogout(SessionTestFixture fixture, MockMvc mvc, SessionRedis redis, Cookie session,
            String csrf) throws Exception {
        var write = ACCOUNT_URL + "/test-write";
        mvc.perform(post(write).cookie(session).header("Origin", ORIGIN))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mvc.perform(post(write).cookie(session).header("Origin", ORIGIN).header("X-CSRF-Token", csrf))
                .andExpect(status().isNoContent());
        mvc.perform(delete(SESSION_URL).cookie(session)).andExpect(status().isForbidden());
        doThrow(new SessionAccess.Unavailable(null)).when(redis).delete(anyString());
        var logout = mvc.perform(delete(SESSION_URL).cookie(session).header("Origin", ORIGIN))
                .andExpect(status().isNoContent()).andReturn().getResponse();
        assertThat(logout.getHeaders("Set-Cookie")).hasSize(2).allMatch(value -> value.contains("Max-Age=0"));
        assertThat(fixture.count("session_revocation")).isEqualTo(1);
        mvc.perform(delete(SESSION_URL).cookie(session).header("Origin", ORIGIN)).andExpect(status().isNoContent());
        assertThat(fixture.count("session_revocation")).isEqualTo(1);
        mvc.perform(get(SESSION_URL).cookie(session)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
    }

    @Test
    void rejectsInvalidRequestsAndDoesNotPublishASessionWhenRedisWriteFails() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var redis = spy(fixture.redis);
            var account = account(fixture.id, AccessLevel.ADMIN);
            MockMvc mvc = build(fixture, redis, account);
            String[] entry = entry(mvc);
            var entryCookie = new Cookie(SessionAccess.ENTRY_COOKIE, entry[0]);
            mvc.perform(post(SESSION_URL).cookie(entryCookie).header("Origin", ORIGIN)
                            .contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isForbidden()).andExpect(header().string("Cache-Control", "no-store"));
            mvc.perform(post(SESSION_URL).cookie(entryCookie).header("Origin", ORIGIN)
                            .header("X-CSRF-Token", entry[1]).contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.details.fields.email").exists());
            when(account.verifyForSession(EMAIL, PASSWORD))
                    .thenReturn(AccountSessionIdentity.Rejected.INVALID_CREDENTIALS);
            login(mvc, entry).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
            when(account.verifyForSession(EMAIL, PASSWORD)).thenReturn(AccountSessionIdentity.Rejected.DISABLED);
            login(mvc, entry).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_DISABLED"));
            assertThat(fixture.count("session_guard")).isZero();

            when(account.verifyForSession(EMAIL, PASSWORD)).thenReturn(
                    new AccountSessionIdentity.Verified(identity(fixture.id, AccessLevel.ADMIN)));
            doThrow(new SessionAccess.Unavailable(null)).when(redis).write(anyString(), any(), anyLong());
            login(mvc, entry).andExpect(status().isServiceUnavailable()).andExpect(header().doesNotExist("Set-Cookie"))
                    .andExpect(jsonPath("$.code").value("AUTHENTICATION_UNAVAILABLE"));
            assertThat(fixture.count("session_guard")).isEqualTo(1);
            assertThat(fixture.count("session_revocation")).isEqualTo(1);

            var healthyRedis = spy(fixture.redis);
            var rateAccount = account(fixture.id, AccessLevel.ADMIN);
            when(rateAccount.verifyForSession(EMAIL, PASSWORD))
                    .thenReturn(AccountSessionIdentity.Rejected.INVALID_CREDENTIALS);
            MockMvc limitedMvc = build(fixture, healthyRedis, rateAccount);
            String[] context = entry(limitedMvc);
            var defaults = AccountRateLimitSettings.from(RuntimeTestProperties.environment());
            int loginLimit = java.util.stream.Stream.of(AccountRateLimitSettings.Bucket.LOGIN_IP,
                            AccountRateLimitSettings.Bucket.LOGIN_EMAIL, AccountRateLimitSettings.Bucket.LOGIN_ENTRY)
                    .mapToInt(bucket -> defaults.rule(bucket).maximum()).min().orElseThrow();
            boolean rateLimited = false;
            for (int attempt = 0; attempt <= loginLimit; attempt++) {
                var response = login(limitedMvc, context).andReturn().getResponse();
                if (response.getStatus() == 429) {
                    assertThat(response.getContentAsString()).contains("ACCOUNT_ENTRY_RATE_LIMITED");
                    assertThat(Long.parseLong(response.getHeader("Retry-After"))).isPositive();
                    rateLimited = true;
                    break;
                }
                assertThat(response.getStatus()).isEqualTo(401);
            }
            assertThat(rateLimited).isTrue();
        }
    }

    @Test
    void failsClosedOnPostgresqlCommitFailureAndWhenIdleOrCredentialsExpire() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var provider = account(fixture.id, AccessLevel.STUDENT);
            var actual = identity(fixture.id, AccessLevel.STUDENT);
            var missingAccount = identity(UUID.randomUUID(), AccessLevel.STUDENT);
            MockMvc mvc = build(fixture, fixture.redis, provider);
            var entry = entry(mvc);
            when(provider.verifyForSession(EMAIL, PASSWORD))
                    .thenReturn(new AccountSessionIdentity.Verified(missingAccount));
            login(mvc, entry).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("DEPENDENCY_UNAVAILABLE"))
                    .andExpect(header().doesNotExist("Set-Cookie"));
            assertThat(fixture.count("session_guard")).isZero();

            when(provider.verifyForSession(EMAIL, PASSWORD)).thenReturn(new AccountSessionIdentity.Verified(actual));
            var login = login(mvc, entry).andExpect(status().isOk()).andReturn().getResponse();
            var session = new Cookie(SessionAccess.SESSION_COOKIE, cookieValue(login, SessionAccess.SESSION_COOKIE, true));
            var changed = new AccountIdentity(actual.accountId(), actual.email(), actual.displayName(), actual.role(),
                    actual.teacherQualificationStatus(), actual.accountStatus(), actual.accessLevel(), 2, 2);
            when(provider.findIdentity(fixture.id)).thenReturn(Optional.of(changed));
            mvc.perform(get(SESSION_URL).cookie(session)).andExpect(status().isUnauthorized());

            when(provider.findIdentity(fixture.id)).thenReturn(Optional.of(actual));
            fixture.clock.tick(Duration.ofDays(7));
            mvc.perform(get(SESSION_URL).cookie(session)).andExpect(status().isUnauthorized());
        }
    }

    private String[] entry(MockMvc mvc) throws Exception {
        var response = mvc.perform(get(ENTRY_URL)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.limits.passwordMinLength").value(12))
                .andReturn().getResponse();
        return new String[] {cookieValue(response, SessionAccess.ENTRY_COOKIE, true),
                json.readTree(response.getContentAsByteArray()).get("csrfToken").asText()};
    }

    private static org.springframework.test.web.servlet.ResultActions login(MockMvc mvc, String[] entry)
            throws Exception {
        return mvc.perform(post(SESSION_URL).cookie(new Cookie(SessionAccess.ENTRY_COOKIE, entry[0]))
                .header("Origin", ORIGIN).header("X-CSRF-Token", entry[1]).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"STUDENT@example.test","password":"synthetic-test-only"}
                        """));
    }

    private static String cookieValue(MockHttpServletResponse response, String name, boolean httpOnly) {
        String header = response.getHeaders("Set-Cookie").stream().filter(value -> value.startsWith(name + "="))
                .findFirst().orElseThrow();
        assertThat(header).contains("Secure", "Path=/", "SameSite=Lax").doesNotContain("Domain=");
        assertThat(header.contains("HttpOnly")).isEqualTo(httpOnly);
        return header.substring(name.length() + 1, header.indexOf(';'));
    }

    private static MockMvc build(SessionTestFixture fixture, SessionRedis redis, AccountSessionIdentity account) {
        return build(fixture.service(redis, account));
    }

    private static MockMvc build(AccountSessionService service) {
        var beans = new org.springframework.beans.factory.support.StaticListableBeanFactory();
        beans.addBean("sessionAccess", new AccountSessionAccess(service));
        return MockMvcBuilders.standaloneSetup(new AccountSessionController(service), new GuardedController())
                .addFilters(new RequestCorrelation())
                .addInterceptors(new ApiSecurity(beans.getBean(SessionAccess.class)))
                .setControllerAdvice(new ApiErrorAdvice()).build();
    }

    private static AnnotationConfigApplicationContext peerContext(SessionTestFixture fixture) {
        var primary = fixture.bean(PGSimpleDataSource.class);
        var source = new PGSimpleDataSource();
        source.setUrl(primary.getUrl());
        source.setUser(primary.getUser());
        source.setPassword(primary.getPassword());
        var context = new AnnotationConfigApplicationContext();
        try {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("session-peer-it", Map.of(
                    "spring.flyway.enabled", "false", "spring.jpa.hibernate.ddl-auto", "none")));
            context.registerBean(PGSimpleDataSource.class, () -> source);
            context.register(PeerJpaConfiguration.class, SessionGuardStore.class);
            context.refresh();
            return context;
        } catch (RuntimeException failure) {
            context.close();
            throw failure;
        }
    }

    private static AccountSessionIdentity account(UUID id, AccessLevel level) {
        var account = mock(AccountSessionIdentity.class);
        when(account.normalizeEmail("STUDENT@example.test")).thenReturn(EMAIL);
        var identity = identity(id, level);
        when(account.verifyForSession(EMAIL, PASSWORD)).thenReturn(new AccountSessionIdentity.Verified(identity));
        when(account.findIdentity(id)).thenReturn(Optional.of(identity));
        return account;
    }

    private static AccountIdentity identity(UUID id, AccessLevel level) {
        var role = level == AccessLevel.ADMIN ? AccountSessionIdentity.Role.ADMIN : AccountSessionIdentity.Role.STUDENT;
        return new AccountIdentity(id, EMAIL, "示例账号", role, AccountSessionIdentity.TeacherQualificationStatus.NONE,
                AccountSessionIdentity.AccountStatus.ENABLED, level, 1, 1);
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    @EntityScan(basePackages = {"io.github.iy88.project2.account", "io.github.iy88.project2.postgresql"})
    static class PeerJpaConfiguration { }

    @RestController
    static class GuardedController {
        @GetMapping("/api/v1/session-test/admin")
        @ApiAccess(minimum = AccessLevel.ADMIN)
        String admin() {
            return "admin";
        }

        @PostMapping("/api/v1/account/test-write")
        org.springframework.http.ResponseEntity<Void> write() {
            return org.springframework.http.ResponseEntity.noContent().build();
        }
    }
}
