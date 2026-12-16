package com.iflytek.skillhub.auth.connection.workplace;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.local.LocalCredential;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.auth.session.IdentitySessionOriginGuard;
import com.iflytek.skillhub.domain.organization.MembershipSourceType;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationRole;
import com.iflytek.skillhub.domain.organization.OrganizationRoleBinding;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.search.SearchRebuildService;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import jakarta.persistence.EntityManager;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "skillhub.builtin-skills.enabled=false", "skillhub.bootstrap.admin.enabled=false",
        "skillhub.enterprise.oidc.enabled=true", "skillhub.enterprise.oidc-login-enabled=false",
        "skillhub.enterprise.oidc-callback-base-uri=https://registry.example.test",
        "skillhub.enterprise.oidc-self-link-enabled=true", "skillhub.identity.core.mode=ACTIVE",
        "skillhub.enterprise.dingtalk-login-enabled=true", "skillhub.enterprise.wecom-login-enabled=true",
        "skillhub.enterprise.secret-envelope.active-key-id=fixture"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class WorkplaceLoginIntegrationTest {
    private static final String AUTH = "/api/v1/auth/enterprise/";
    private static final String ACCEPT = "{\"confirmed\":true}";
    private static final String PASSWORD = "Local-" + UUID.randomUUID();
    @Container static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>(PostgresTestImage.name());
    @Container static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DB::getJdbcUrl);
        registry.add("spring.datasource.username", DB::getUsername);
        registry.add("spring.datasource.password", DB::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("skillhub.enterprise.secret-envelope.keys", () -> "fixture:" + Base64.getEncoder().encodeToString(new byte[32]));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Reference {
        @Bean WorkplaceReferenceServer vendor() throws Exception { return new WorkplaceReferenceServer(); }
        @Bean @Primary WorkplaceProtocolClient referenceClient(WorkplaceReferenceServer vendor) { return vendor.client(); }
        @Bean RedisConnection isolatedRedis() { return new RedisConnection(); }
        @Bean @Primary EnterpriseLoginConfirmationStore sharedStore(ObjectMapper mapper, RedisConnection redis) {
            return new EnterpriseLoginConfirmationStore(mapper, new StringRedisTemplate(redis.factory));
        }
    }

    static class RedisConnection implements AutoCloseable {
        private final LettuceConnectionFactory factory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        RedisConnection() { factory.afterPropertiesSet(); }
        @Override public void close() { factory.destroy(); }
    }

    @MockitoBean ObjectStorageService storage;
    @MockitoBean SearchRebuildService search;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entities;
    @Autowired TransactionTemplate transactions;
    @Autowired PasswordEncoder encoder;
    @Autowired EnterpriseIdentityRolloutProperties rollout;
    @Autowired IdentitySessionOriginGuard guard;
    @Autowired WorkplaceReferenceServer vendor;

    private record Tenant(String id, String admin, String secrets, String auditor) {
        String path() { return "/api/v1/organizations/" + id + "/login-connections"; }
    }

    private Tenant tenant() {
        return transactions.execute(tx -> {
            String admin = UUID.randomUUID().toString();
            String secrets = UUID.randomUUID().toString();
            String auditor = UUID.randomUUID().toString();
            Instant now = Instant.now();
            for (String id : List.of(admin, secrets, auditor)) entities.persist(new UserAccount(id, id, id + "@example.test", ""));
            entities.flush();
            entities.persist(new LocalCredential(admin, admin, encoder.encode(PASSWORD)));
            var org = Organization.create("team-" + admin, "Company", admin, now);
            entities.persist(org);
            entities.flush();
            for (String id : List.of(admin, secrets, auditor)) {
                var member = OrganizationMembership.provisioned(org.getId(), MembershipSourceType.MANUAL, id, id, null, now);
                member.activate(id, now);
                entities.persist(member);
            }
            entities.flush();
            entities.persist(OrganizationRoleBinding.grant(org.getId(), admin, OrganizationRole.IDENTITY_ADMIN, admin, now));
            entities.persist(OrganizationRoleBinding.grant(org.getId(), secrets, OrganizationRole.LOGIN_SECRET_ADMIN, admin, now));
            entities.persist(OrganizationRoleBinding.grant(org.getId(), auditor, OrganizationRole.ORG_AUDITOR, admin, now));
            return new Tenant(org.getId(), admin, secrets, auditor);
        });
    }

    private static PlatformPrincipal principal(String userId) {
        return new PlatformPrincipal(userId, userId, null, null, "local", Set.of());
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String id, MockHttpSession session) {
        var user = principal(id);
        session.setAttribute("platformPrincipal", user);
        return request.secure(true).session(session).with(authentication(new UsernamePasswordAuthenticationToken(user, null, List.of())));
    }

    private ResultActions submit(String id, String path, String body) throws Exception {
        var request = as(post(path), id, new MockHttpSession()).with(csrf());
        if (body != null) request.contentType("application/json").content(body);
        return mvc.perform(request);
    }

    private JsonNode data(ResultActions actions) throws Exception {
        return mapper.readTree(actions.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).path("data");
    }

    private static String parameter(String uri, String name) {
        return UriComponentsBuilder.fromUriString(uri).build().getQueryParams().getFirst(name);
    }

    private static Cookie cookie(MockHttpServletResponse response, String name) {
        String header = response.getHeaders("Set-Cookie").stream().filter(h -> h.startsWith(name + "=")).findFirst().orElseThrow();
        assertThat(header).contains("HttpOnly", "Secure", "SameSite=Lax");
        return new Cookie(name, header.substring(name.length() + 1, header.indexOf(';')));
    }

    private record Challenge(String state, Cookie binding) {}
    private record Attempt(String path, Cookie binding) {}

    private static Challenge challenge(MockHttpServletResponse response, String url) {
        String state = parameter(url, "state");
        return new Challenge(state, cookie(response, "__Secure-SKILLHUB_WORKPLACE_" + state));
    }

    private Challenge start(String callback) throws Exception {
        var result = mvc.perform(get(callback.replace("/callback", "/start")).secure(true)
                .param("returnTo", "/private/skill?view=files#info")).andExpect(status().isFound()).andReturn().getResponse();
        return challenge(result, result.getRedirectedUrl());
    }

    private MockHttpServletRequestBuilder callback(String uri, Challenge tx, Workplace provider) {
        var request = get(uri).secure(true).cookie(tx.binding()).param("state", tx.state()).param("code", "synthetic-code");
        return provider == Workplace.DINGTALK ? request.param("authCode", "synthetic-code") : request;
    }

    private static Attempt attempt(MockHttpServletResponse result) {
        assertThat(result.getRedirectedUrl()).startsWith("/login/organization-confirmation?");
        return new Attempt(AUTH + "confirmation/" + parameter(result.getRedirectedUrl(), "attempt"),
                cookie(result, "__Secure-SKILLHUB_ENT_CONFIRMATION"));
    }

    private MockHttpSession confirm(Attempt attempt) throws Exception {
        var result = mvc.perform(post(attempt.path() + "/continue").secure(true).cookie(attempt.binding()).with(csrf()));
        assertThat(data(result).path("redirectTo").asText()).isEqualTo("/private/skill?view=files#info");
        return (MockHttpSession) result.andReturn().getRequest().getSession(false);
    }

    @ParameterizedTest
    @EnumSource(value = Workplace.class, names = "WECOM")
    void requiresTrialAndRegistrationThenSerializesFirstLoginAndRevokesSessions(Workplace provider) throws Exception {
        Tenant org = tenant();
        var viewer = new MockHttpSession();
        var previous = rollout.getOrganizationAllowlist();
        String create = org.path() + "/" + provider.key();
        String config = "{\"displayName\":\"Work\",\"configuration\":{\"corpId\":\"corp\",\"appId\":\"123\"}}";
        submit(org.admin(), create, config).andExpect(status().isNotFound());
        rollout.setOrganizationAllowlist(Set.of(org.id()));
        try {
            String secret = UUID.randomUUID().toString();
            String secretInput = mapper.createObjectNode().put("clientSecret", secret).toString();
            var draft = data(submit(org.admin(), create, config));
            String id = draft.path("id").asText();
            String path = org.path() + "/" + id;
            String callback = java.net.URI.create(draft.path(provider.key() + "CallbackUrl").asText()).getPath();
            String write = path + "/revisions/" + draft.path("latestRevision").path("id").asText() + "/secret";
            submit(org.admin(), write, secretInput).andExpect(status().isForbidden());
            var saved = data(submit(org.secrets(), write, secretInput));
            assertThat(saved.toString()).doesNotContain(secret);
            String revision = saved.path("latestRevision").path("id").asText();
            String operations = path + "/revisions/" + revision;
            submit(tenant().admin(), operations + "/test", null).andExpect(status().isForbidden());
            assertThat(data(submit(org.admin(), operations + "/test", null)).path("success").asBoolean()).isTrue();
            submit(org.admin(), operations + "/activate", ACCEPT).andExpect(status().isConflict());
            var trial = mvc.perform(as(get(path + "/" + provider.key() + "-trial").param("revisionId", revision),
                    org.admin(), viewer)).andExpect(status().isFound()).andReturn().getResponse();
            var trialState = challenge(trial, trial.getRedirectedUrl());
            var trialResult = mvc.perform(as(callback(callback, trialState, provider), org.admin(), viewer))
                    .andExpect(status().isFound()).andReturn().getResponse();
            assertThat(trialResult.getRedirectedUrl()).endsWith(provider.key() + "Trial=passed");
            assertThat(viewer.getAttribute("platformPrincipal")).isEqualTo(principal(org.admin()));
            String subject = provider == Workplace.DINGTALK ? "unionEmployee" : "InternalUser";
            var active = data(submit(org.admin(), operations + "/activate", ACCEPT));
            assertThat(active.path("health").path("maskedSubject").asText()).isNotBlank().doesNotContain(subject);
            assertThat(count(id)).isZero();

            var overview = data(mvc.perform(as(get("/api/v1/organizations/" + org.id() + "/onboarding-overview"),
                    org.admin(), viewer))).path("login");
            assertThat(overview.path("available").asBoolean()).isTrue();
            assertThat(overview.at("/connections/0/protocol").asText()).isEqualTo(provider.name());
            assertThat(overview.at("/connections/0/publiclyAvailable").asBoolean()).isTrue();
            String discover = mapper.createObjectNode().put("identifier", "team-" + org.admin()).toString();
            var options = data(mvc.perform(post(AUTH + "discovery").contentType("application/json").content(discover)));
            assertThat(options.at("/organizations/0/loginOptions/0/protocol").asText()).isEqualTo(provider.name());
            String base = rollout.getOidcCallbackBaseUri();
            rollout.setOidcCallbackBaseUri(base + "/new");
            try {
                var hidden = data(mvc.perform(post(AUTH + "discovery").contentType("application/json").content(discover)));
                assertThat(hidden.path("organizations")).isEmpty();
                submit(org.admin(), operations + "/activate", ACCEPT).andExpect(status().isConflict());
            } finally {
                rollout.setOidcCallbackBaseUri(base);
            }
            var ambiguous = start(callback);
            var conflict = get(callback).secure(true).cookie(ambiguous.binding()).param("state", ambiguous.state())
                    .param("code", "synthetic-code").param("authCode", "different-code");
            assertThat(mvc.perform(conflict).andReturn().getResponse().getRedirectedUrl()).contains("enterpriseError=unavailable");
            var cancelled = start(callback);
            var declined = get(callback).secure(true).cookie(cancelled.binding())
                    .param("state", cancelled.state()).param("error", "access_denied");
            assertThat(mvc.perform(declined).andReturn().getResponse().getRedirectedUrl()).contains("enterpriseError=unavailable");
            assertThat(mvc.perform(callback(callback, cancelled, provider)).andReturn().getResponse().getRedirectedUrl())
                    .contains("enterpriseError=unavailable");

            var unregistered = attempt(mvc.perform(callback(callback, start(callback), provider)).andReturn().getResponse());
            mvc.perform(post(unregistered.path() + "/continue").secure(true).cookie(unregistered.binding()).with(csrf()))
                    .andExpect(status().isBadRequest());
            assertThat(count(id)).isZero();
            var registration = mapper.createObjectNode().put("expectedRevisionId", revision)
                    .put("subject", subject).put("displayName", "Employee");
            var registered = data(submit(org.admin(), path + "/" + provider.key() + "-registrations", registration.toString()));
            String member = registered.path("membershipId").asText();
            var first = start(callback);
            var second = start(callback);
            assertThat(second.binding().getName()).isNotEqualTo(first.binding().getName());
            var wrong = new Challenge(first.state(), new Cookie(first.binding().getName(), second.binding().getValue()));
            assertThat(mvc.perform(callback(callback, wrong, provider)).andReturn().getResponse().getRedirectedUrl())
                    .contains("enterpriseError=unavailable");
            var left = attempt(mvc.perform(callback(callback, first, provider)).andReturn().getResponse());
            assertThat(mvc.perform(callback(callback, first, provider)).andReturn().getResponse().getRedirectedUrl())
                    .contains("enterpriseError=unavailable");
            var right = attempt(mvc.perform(callback(callback, second, provider)).andReturn().getResponse());
            var preview = data(mvc.perform(get(left.path()).secure(true).cookie(left.binding())));
            assertThat(preview.path("protocol").asText()).isEqualTo(provider.name());
            assertThat(preview.path("destination").asText()).isEqualTo("/private/skill");
            assertThat(preview.toString()).doesNotContain(subject);
            var barrier = new CyclicBarrier(2);
            MockHttpSession session;
            try (var pool = Executors.newFixedThreadPool(2)) {
                var one = pool.submit(() -> { barrier.await(10, TimeUnit.SECONDS); return confirm(left); });
                var two = pool.submit(() -> { barrier.await(10, TimeUnit.SECONDS); return confirm(right); });
                session = one.get(20, TimeUnit.SECONDS);
                assertThat(two.get(20, TimeUnit.SECONDS).getAttribute("platformPrincipal"))
                        .isEqualTo(session.getAttribute("platformPrincipal"));
            }
            assertThat(session.getAttribute("enterprise.membershipId")).isEqualTo(member);
            assertThat(count(id)).isOne();
            var principal = (PlatformPrincipal) session.getAttribute("platformPrincipal");
            assertThat(guard.isAllowed(session, principal)).isTrue();
            var newer = data(submit(org.secrets(), operations + "/secret", secretInput));
            var next = newer.path("latestRevision").path("id").asText();
            submit(org.admin(), path + "/revisions/" + next + "/activate", ACCEPT).andExpect(status().isConflict());
            var repeat = confirm(attempt(mvc.perform(callback(callback, start(callback), provider)).andReturn().getResponse()));
            assertThat(repeat.getAttribute("platformPrincipal")).isEqualTo(principal);
            var stale = attempt(mvc.perform(callback(callback, start(callback), provider)).andReturn().getResponse());
            data(submit(org.admin(), path + "/suspend", ACCEPT));
            data(submit(org.admin(), operations + "/resume", ACCEPT));
            assertThat(guard.isAllowed(session, principal)).isFalse();
            mvc.perform(post(stale.path() + "/continue").secure(true).cookie(stale.binding()).with(csrf()))
                    .andExpect(status().is4xxClientError());
            var fresh = confirm(attempt(mvc.perform(callback(callback, start(callback), provider)).andReturn().getResponse()));
            assertThat(guard.isAllowed(fresh, principal)).isTrue();
            assertThat(count(id)).isOne();
            exerciseLink(org, provider, id, callback);
            mvc.perform(as(get(path + "/audit"), org.admin(), viewer)).andExpect(status().isForbidden());
            var audit = data(mvc.perform(as(get(path + "/audit").param("category", "AUTHENTICATION"),
                    org.auditor(), new MockHttpSession())));
            assertThat(audit.at("/items/0/action").asText()).isEqualTo(provider.name() + "_AUTHENTICATION_DENIED");
            assertThat(audit.at("/items/0/revisionId").asText()).isEqualTo(revision);
            assertThat(audit.toString()).doesNotContain(subject, secret, PASSWORD, "detailJson");
        } finally {
            rollout.setOrganizationAllowlist(previous);
        }
    }

    private Attempt linkAttempt(Tenant org, String path, String callback, Workplace provider,
                                String input, MockHttpSession session) throws Exception {
        var start = mvc.perform(as(post(path + "/start"), org.admin(), session).with(csrf())
                .contentType("application/json").content(input));
        var url = data(start).path("authorizationUrl").asText();
        var challenge = challenge(start.andReturn().getResponse(), url);
        var back = as(callback(callback, challenge, provider), org.admin(), session);
        return attempt(mvc.perform(back).andExpect(status().isFound()).andReturn().getResponse());
    }

    private ResultActions act(Tenant org, MockHttpSession session, Attempt attempt, String action) throws Exception {
        return mvc.perform(as(post(attempt.path() + action), org.admin(), session).cookie(attempt.binding()).with(csrf()));
    }

    private void exerciseLink(Tenant org, Workplace provider, String id, String callback) throws Exception {
        String path = "/api/v1/organizations/" + org.id() + "/" + provider.key() + "-link";
        var session = new MockHttpSession();
        var options = data(mvc.perform(as(get(path + "/options"), org.admin(), session))).path("connections");
        assertThat(options).hasSize(1);
        var form = mapper.createObjectNode().put("publicHandle", options.get(0).path("publicHandle").asText());
        submit(org.admin(), path + "/start", form.put("password", "invalid").toString()).andExpect(status().isBadRequest());
        String input = form.put("password", PASSWORD).toString();
        var taken = linkAttempt(org, path, callback, provider, input, session);
        act(org, session, taken, "/continue").andExpect(status().isBadRequest());
        assertThat(count(id)).isOne();
        if (provider == Workplace.DINGTALK) {
            vendor.override("/v1.0/contact/users/me", "{\"unionId\":\"secondEmployee\"}");
            vendor.override("/topapi/v2/user/get", "{\"errcode\":0,\"result\":{\"userid\":\"u\",\"unionid\":\"secondEmployee\",\"active\":true}}");
        } else {
            vendor.override("/cgi-bin/auth/getuserinfo", "{\"errcode\":0,\"userid\":\"SecondEmployee\"}");
            vendor.override("/cgi-bin/user/get", "{\"errcode\":0,\"userid\":\"secondemployee\",\"status\":1}");
        }
        try {
            var cancelled = linkAttempt(org, path, callback, provider, input, session);
            data(act(org, session, cancelled, "/cancel"));
            act(org, session, cancelled, "/continue").andExpect(status().isBadRequest());
            assertThat(count(id)).isOne();
            var link = linkAttempt(org, path, callback, provider, input, session);
            act(org, new MockHttpSession(), link, "/continue").andExpect(status().isBadRequest());
            assertThat(data(act(org, session, link, "/continue")).path("redirectTo").asText())
                    .isEqualTo("/dashboard/organizations?" + provider.key() + "Link=linked");
            assertThat(count(id)).isEqualTo(2);
            assertThat(session.getAttribute("platformPrincipal")).isEqualTo(principal(org.admin()));
            var login = confirm(attempt(mvc.perform(callback(callback, start(callback), provider)).andReturn().getResponse()));
            assertThat(((PlatformPrincipal) login.getAttribute("platformPrincipal")).userId()).isEqualTo(org.admin());
            assertThat(data(mvc.perform(as(get(path + "/options"), org.admin(), session))).path("connections")).isEmpty();
        } finally {
            vendor.reset();
        }
    }

    private int count(String connectionId) {
        return jdbc.queryForObject("SELECT count(*) FROM external_identity WHERE connection_id = ?", Integer.class, connectionId);
    }
}
