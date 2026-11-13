package com.covia.api.auth.security;

import com.covia.api.auth.support.AuthWebTestConfig;
import com.covia.api.auth.support.IsolatedRedisServer;
import com.covia.api.user.api.login.UserLoginQuery;
import com.covia.api.user.api.login.dto.LoginAccount;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.session.autoconfigure.SessionAutoConfiguration;
import org.springframework.boot.session.data.redis.autoconfigure.SessionDataRedisAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.data.redis.RedisIndexedSessionRepository;
import org.springframework.session.Session;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Tag("redis-integration")
@ExtendWith(MockitoExtension.class)
class RedisLoginSessionIntegrationTest {

    private static final String EMAIL = "member@example.com";
    private static final String PASSWORD = "Password123!";
    private static final JsonMapper JSON = new JsonMapper();

    @TempDir
    private static Path redisDirectory;

    private static IsolatedRedisServer redisServer;

    @Mock
    private UserLoginQuery userLoginQuery;

    // Load production session settings, with only the connection and server port isolated for tests.
    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    SessionDataRedisAutoConfiguration.class, SessionAutoConfiguration.class))
            .withUserConfiguration(AuthWebTestConfig.class)
            .withInitializer(context -> {
                try {
                    new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yaml"))
                            .forEach(source -> context.getEnvironment().getPropertySources().addLast(source));
                } catch (java.io.IOException ex) {
                    throw new java.io.UncheckedIOException(ex);
                }
            })
            .withPropertyValues("SPRING_PROFILES_ACTIVE=test", "server.port=0")
            .withBean(LettuceConnectionFactory.class,
                    () -> new LettuceConnectionFactory("127.0.0.1", redisServer.port()))
            .withBean(UserLoginQuery.class, () -> userLoginQuery);

    @BeforeAll
    static void startRedis() throws Exception {
        redisServer = IsolatedRedisServer.start(redisDirectory);
    }

    @AfterAll
    static void stopRedis() throws Exception {
        if (redisServer != null) {
            redisServer.close();
        }
    }

    @Test
    void configuredNamespaceSeparatesSessionKeysByProfile() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            MockMvc mvc = mvc(context);
            Cookie sessionCookie = csrf(mvc, null).cookie();
            var redis = redis(context);

            assertThat(redis.keys("*:sessions:" + sessionId(sessionCookie)))
                    .containsExactly("covia:session:test:sessions:" + sessionId(sessionCookie));
        });
    }

    @Test
    void loginRotatesTheCookieAndRestoresCredentialsFreeAuthenticationFromRedis() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            MockMvc mvc = mvc(context);
            stubAccount(context);
            BrowserSession before = csrf(mvc, null);
            Cookie authenticated = login(mvc, before);

            assertThat(authenticated.getValue()).isNotEqualTo(before.cookie().getValue());
            var repository = context.getBean(RedisIndexedSessionRepository.class);
            assertThat(repository.findById(sessionId(before.cookie()))).isNull();
            Session saved = repository.findById(sessionId(authenticated));
            assertThat(saved).isNotNull();
            assertThat(saved.getMaxInactiveInterval()).isEqualTo(Duration.ofHours(6));
            SecurityContext security = saved.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
            assertThat(security.getAuthentication().getCredentials()).isNull();
            var principal = (LoginUserDetails) security.getAuthentication().getPrincipal();
            assertThat(principal.getPassword()).isNull();
            assertThat(principal.getUserId()).isEqualTo(42L);

            mvc.perform(get("/api/auth/session").cookie(authenticated))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.email").value(EMAIL));
            mvc.perform(get("/api/auth/session").cookie(before.cookie())).andExpect(status().isUnauthorized());
            verify(userLoginQuery).findByEmail(EMAIL);
        });
    }

    @Test
    void authenticatedRequestsRefreshTheRedisSessionLifetimeToSixHours() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            MockMvc mvc = mvc(context);
            stubAccount(context);
            Cookie authenticated = login(mvc, csrf(mvc, null));
            var redis = redis(context);
            String key = sessionKey(redis, authenticated).replace(":sessions:", ":sessions:expires:");
            assertSixHourTtl(redis, key);
            assertThat(redis.expire(key, Duration.ofMinutes(1))).isTrue();

            mvc.perform(get("/api/auth/session").cookie(authenticated)).andExpect(status().isOk());

            assertSixHourTtl(redis, key);
        });
    }

    @Test
    void expiredRedisSessionCannotAuthenticateUsingTheOldCookie() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            MockMvc mvc = mvc(context);
            stubAccount(context);
            Cookie authenticated = login(mvc, csrf(mvc, null));
            var redis = redis(context);
            String key = sessionKey(redis, authenticated);
            assertThat(redis.expire(key, Duration.ofMillis(20))).isTrue();
            await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10))
                    .until(() -> !Boolean.TRUE.equals(redis.hasKey(key)));

            mvc.perform(get("/api/auth/session").cookie(authenticated)).andExpect(status().isUnauthorized());
        });
    }

    @Test
    void logoutDeletesTheStoredSessionExpiresTheCookieAndPreventsReuse() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            MockMvc mvc = mvc(context);
            stubAccount(context);
            Cookie authenticated = login(mvc, csrf(mvc, null));
            BrowserSession refreshed = csrf(mvc, authenticated);

            mvc.perform(post("/api/auth/logout").cookie(authenticated)
                            .header("X-CSRF-TOKEN", refreshed.csrfToken()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value("COM_SUC-001"))
                    .andExpect(cookie().maxAge("SESSION", 0));

            assertThat(context.getBean(RedisIndexedSessionRepository.class).findById(sessionId(authenticated))).isNull();
            mvc.perform(get("/api/auth/session").cookie(authenticated)).andExpect(status().isUnauthorized());
        });
    }

    private void stubAccount(WebApplicationContext context) {
        String hash = context.getBean(PasswordEncoder.class).encode(PASSWORD);
        when(userLoginQuery.findByEmail(EMAIL)).thenReturn(Optional.of(
                new LoginAccount(42L, EMAIL, hash, "USER", true)));
    }

    private static MockMvc mvc(WebApplicationContext context) {
        return MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSessionRepositoryFilter", Filter.class))
                .apply(springSecurity()).build();
    }

    private static StringRedisTemplate redis(WebApplicationContext context) {
        return new StringRedisTemplate(context.getBean(RedisConnectionFactory.class));
    }

    private static BrowserSession csrf(MockMvc mvc, Cookie existing) throws Exception {
        var request = get("/api/auth/csrf");
        if (existing != null) {
            request.cookie(existing);
        }
        var response = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse();
        Cookie current = response.getCookie("SESSION");
        String token = JSON.readTree(response.getContentAsString()).get("data").get("token").asString();
        return new BrowserSession(current != null ? current : existing, token);
    }

    private static Cookie login(MockMvc mvc, BrowserSession before) throws Exception {
        var response = mvc.perform(post("/api/auth/login").cookie(before.cookie())
                        .header("X-CSRF-TOKEN", before.csrfToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.createObjectNode().put("email", EMAIL).put("password", PASSWORD).toString()))
                .andExpect(status().isOk()).andReturn().getResponse();
        Cookie current = response.getCookie("SESSION");
        assertThat(current).isNotNull();
        return current;
    }

    private static String sessionId(Cookie cookie) {
        return new String(Base64.getDecoder().decode(cookie.getValue()), StandardCharsets.UTF_8);
    }

    private static String sessionKey(StringRedisTemplate redis, Cookie cookie) {
        var keys = redis.keys("*:sessions:" + sessionId(cookie));
        assertThat(keys).hasSize(1);
        return keys.iterator().next();
    }

    private static void assertSixHourTtl(StringRedisTemplate redis, String key) {
        assertThat(redis.getExpire(key, TimeUnit.SECONDS)).isBetween(21_590L, 21_600L);
    }

    private record BrowserSession(Cookie cookie, String csrfToken) {
    }
}
