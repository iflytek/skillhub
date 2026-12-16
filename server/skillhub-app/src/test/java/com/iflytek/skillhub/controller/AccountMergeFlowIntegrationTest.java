package com.iflytek.skillhub.controller;

import com.iflytek.skillhub.support.PostgresTestImage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.exception.AuthFlowException;
import com.iflytek.skillhub.auth.federation.adapter.LegacyOAuthIdentityCoordinate;
import com.iflytek.skillhub.auth.identity.IdentityBindingService;
import com.iflytek.skillhub.auth.oauth.OAuthClaims;
import com.iflytek.skillhub.auth.local.LocalCredential;
import com.iflytek.skillhub.auth.local.LocalCredentialRepository;
import com.iflytek.skillhub.auth.merge.AccountMergeRequest;
import com.iflytek.skillhub.auth.merge.AccountMergeRequestRepository;
import com.iflytek.skillhub.auth.merge.AccountMergeService;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.auth.token.ApiTokenService;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessService;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.domain.user.UserStatus;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class AccountMergeFlowIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("skillhub.builtin-skills.enabled", () -> false);
        registry.add("skillhub.auth.enforce-active-user-check", () -> true);
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserAccountRepository userAccountRepository;
    @Autowired private LocalCredentialRepository localCredentialRepository;
    @Autowired private AccountMergeRequestRepository mergeRequestRepository;
    @Autowired private AccountMergeService mergeService;
    @Autowired private ApiTokenService apiTokenService;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private IdentityBindingService bindingService;
    @Autowired private NamespaceAccessService access;

    private record Pair(String primary, String secondary, String username, long team, String token, String org) {}

    private Pair accounts() {
        String suffix = UUID.randomUUID().toString();
        String primary = "primary-" + suffix;
        String secondary = "secondary-" + suffix;
        String username = "login-" + suffix;
        userAccountRepository.save(new UserAccount(primary, "Primary", null, null));
        userAccountRepository.save(new UserAccount(secondary, "Secondary", null, null));
        localCredentialRepository.save(new LocalCredential(secondary, username, "hash"));
        jdbcTemplate.update("insert into organization (id, slug, display_name, created_by) values (?, ?, 'Private', ?)",
                suffix, "org-" + suffix, primary);
        long team = jdbcTemplate.queryForObject("""
                insert into namespace (slug, display_name, type, created_by) values (?, 'Team', 'TEAM', ?) returning id
                """, Long.class, "team-" + suffix, primary);
        jdbcTemplate.update("insert into namespace_member (namespace_id, user_id, role) values (?, ?, 'ADMIN')", team, secondary);
        jdbcTemplate.update("insert into user_role_binding (user_id, role_id) select ?, id from role where code = 'AUDITOR'", secondary);
        jdbcTemplate.update("insert into identity_binding (provider_code, subject, user_id) values ('github', ?, ?)", suffix, secondary);
        String token = apiTokenService.createToken(secondary, "automation", "[]").rawToken();
        return new Pair(primary, secondary, username, team, token, suffix);
    }

    private long approve(Pair pair) {
        long id = mergeService.initiate(pair.primary(), pair.username()).mergeRequestId();
        mergeService.verify(pair.secondary(), id);
        return id;
    }

    private void assertUnchanged(Pair pair) {
        assertThat(userAccountRepository.findById(pair.primary()).orElseThrow().getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(userAccountRepository.findById(pair.secondary()).orElseThrow().getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(localCredentialRepository.findByUsernameIgnoreCase(pair.username()).orElseThrow().getUserId()).isEqualTo(pair.secondary());
        assertThat(apiTokenService.validateToken(pair.token())).isPresent();
        assertThat(access.findRole(pair.team(), pair.secondary())).contains(NamespaceRole.ADMIN);
        assertThat(access.findRole(pair.team(), pair.primary())).isEmpty();
        assertThat(jdbcTemplate.queryForList("select user_id from user_role_binding where user_id in (?, ?)",
                String.class, pair.primary(), pair.secondary())).containsExactly(pair.secondary());
        assertThat(jdbcTemplate.queryForObject("select user_id from identity_binding where subject = ?", String.class, pair.org()))
                .isEqualTo(pair.secondary());
    }

    private void member(Pair pair, String actor, String status) {
        jdbcTemplate.update("""
                insert into organization_membership (id, organization_id, user_id, status, source_type)
                values (?, ?, ?, ?, 'MANUAL')
                """, pair.org(), pair.org(), actor, status);
    }

    private void identity(Pair pair, String actor) {
        jdbcTemplate.update("""
                insert into login_connection (id, public_handle, scope_type, organization_id, display_name, adapter_key)
                values (?, ?, 'ORGANIZATION', ?, 'Private', 'oidc')
                """, pair.org(), pair.org(), pair.org());
        jdbcTemplate.update("""
                insert into external_identity (id, organization_id, connection_id, issuer, subject_type, subject_value, user_id, status)
                values (?, ?, ?, 'https://private.example', 'oidc', 'sensitive', ?, 'REVOKED')
                """, pair.org(), pair.org(), pair.org(), actor);
    }

    private void grant(Pair pair, String actor) {
        jdbcTemplate.update("""
                insert into directory_connection (id, organization_id, secret_hash, token_hint, created_by)
                values (?, ?, repeat('a', 64), 'test', ?)
                """, pair.org(), pair.org(), pair.primary());
        jdbcTemplate.update("""
                insert into organization_namespace_entitlement_mapping
                  (id, organization_id, directory_connection_id, external_group_id, namespace_id, namespace_role,
                   status, created_by, updated_by, created_at, updated_at)
                values (?, ?, ?, 'group', ?, 'MEMBER', 'ACTIVE', ?, ?, now(), now())
                """, pair.org(), pair.org(), pair.org(), pair.team(), pair.primary(), pair.primary());
        jdbcTemplate.update("""
                insert into organization_namespace_entitlement_grant
                  (id, organization_id, mapping_id, directory_connection_id, external_group_id, namespace_id,
                   user_id, namespace_role, status, created_at, updated_at)
                values (?, ?, ?, ?, 'group', ?, ?, 'MEMBER', 'REVOKED', now(), now())
                """, pair.org(), pair.org(), pair.org(), pair.org(), pair.team(), actor);
    }

    @ParameterizedTest
    @CsvSource({"true,DEPROVISIONED", "false,DEPROVISIONED", "true,SUSPENDED", "false,PROVISIONED",
            "true,IDENTITY", "false,IDENTITY", "true,GRANT", "false,GRANT"})
    void eitherSideWithRetainedEnterpriseHistoryBlocksEvenDirectCalls(boolean primary, String kind) throws Exception {
        Pair pair = accounts();
        String linked = primary ? pair.primary() : pair.secondary();
        switch (kind) {
            case "IDENTITY" -> identity(pair, linked);
            case "GRANT" -> grant(pair, linked);
            default -> member(pair, linked, kind);
        }
        mockMvc.perform(get("/api/v1/account/merge/overview").with(authentication(auth(linked))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.restricted").value(true));
        String response = mockMvc.perform(post("/api/v1/account/merge/initiate")
                        .with(authentication(auth(pair.primary()))).with(csrf()).locale(java.util.Locale.ENGLISH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(Map.of("secondaryIdentifier", pair.username()))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.msg").value(org.hamcrest.Matchers.containsString("My organizations")))
                .andReturn().getResponse().getContentAsString();
        assertThat(response).doesNotContain(pair.org(), "Private", "sensitive", kind);
        assertThat(mergeRequestRepository.findOpen(pair.primary(), Instant.now())).isEmpty();
        assertUnchanged(pair);
    }

    @ParameterizedTest
    @CsvSource({"true,true", "false,true", "true,false", "false,false"})
    void newMembershipBlocksApprovalOrConfirmationButNotCancellation(boolean primary, boolean approved) throws Exception {
        Pair pair = accounts();
        long id = mergeService.initiate(pair.primary(), pair.username()).mergeRequestId();
        if (approved) mergeService.verify(pair.secondary(), id);
        member(pair, primary ? pair.primary() : pair.secondary(), "ACTIVE");
        mockMvc.perform(get("/api/v1/account/merge/overview").with(authentication(auth(pair.primary()))))
                .andExpect(jsonPath("$.data.requests[0].restricted").value(true))
                .andExpect(jsonPath("$.data.requests[0].otherUserId").doesNotExist());
        String action = approved ? "confirm" : "verify";
        mockMvc.perform(post("/api/v1/account/merge/" + action)
                        .with(authentication(auth(approved ? pair.primary() : pair.secondary()))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(Map.of("mergeRequestId", id))))
                .andExpect(status().isConflict());
        assertThat(mergeRequestRepository.findById(id).orElseThrow().getStatus()).isEqualTo(approved ? "VERIFIED" : "PENDING");
        mergeService.cancel(pair.secondary(), id);
        assertThat(mergeRequestRepository.findById(id).orElseThrow().getStatus()).isEqualTo("CANCELLED");
        assertUnchanged(pair);
    }

    private void shadow(Pair pair, String owner, String subject) {
        String connection = LegacyOAuthIdentityCoordinate.connectionId("github");
        jdbcTemplate.update("""
                insert into login_connection (id, public_handle, scope_type, system_key, display_name, status, adapter_key)
                values (?, ?, 'PLATFORM', 'legacy.oauth.github', 'GitHub', 'ACTIVE', 'legacy-oauth') on conflict do nothing
                """, connection, connection);
        jdbcTemplate.update("""
                insert into external_identity (id, connection_id, issuer, subject_type, subject_value, user_id)
                select 'legacy-binding-' || id, ?, 'urn:skillhub:legacy-oauth', 'legacy-oauth-subject', ?, ?
                  from identity_binding where provider_code = 'github' and subject = ?
                """, connection, subject, owner, pair.org());
    }

    @Test
    void concurrentConfirmOnlyMovesMatchingPublicShadowOnceAndEndsOldSession() throws Exception {
        Pair pair = accounts();
        shadow(pair, pair.secondary(), pair.org());
        var oldSession = new org.springframework.mock.web.MockHttpSession();
        oldSession.setAttribute("SPRING_SECURITY_CONTEXT", new org.springframework.security.core.context.SecurityContextImpl(auth(pair.secondary())));
        mockMvc.perform(get("/api/v1/auth/me").session(oldSession)).andExpect(status().isOk());
        long id = approve(pair);
        mockMvc.perform(get("/api/v1/account/merge/overview").with(authentication(auth(pair.primary()))))
                .andExpect(jsonPath("$.data.requests[0].primary").value(true))
                .andExpect(jsonPath("$.data.requests[0].otherUserId").value(pair.secondary()))
                .andExpect(jsonPath("$.data.requests[0].verified").value(true));
        var start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> { start.await(); return confirmOrReject(pair.primary(), id); });
            var second = executor.submit(() -> { start.await(); return confirmOrReject(pair.primary(), id); });
            start.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS)).isNotEqualTo(second.get(10, TimeUnit.SECONDS));
        }
        assertThat(confirmOrReject(pair.primary(), id)).isFalse();
        mockMvc.perform(get("/api/v1/auth/me").session(oldSession)).andExpect(status().isUnauthorized());
        assertThat(oldSession.getAttribute("SPRING_SECURITY_CONTEXT")).isNull();
        assertThat(apiTokenService.validateToken(pair.token())).isEmpty();
        assertThat(access.findRole(pair.team(), pair.primary())).contains(NamespaceRole.ADMIN);
        assertThat(access.findRole(pair.team(), pair.secondary())).isEmpty();
        assertThat(jdbcTemplate.queryForObject("select user_id from external_identity where subject_value=? and version=1",
                String.class, pair.org())).isEqualTo(pair.primary());
        assertThat(bindingService.bindOrCreate(new OAuthClaims("github", pair.org(), null, false, "login", Map.of()),
                UserStatus.ACTIVE).userId()).isEqualTo(pair.primary());
        assertThat(jdbcTemplate.queryForList("""
                select action from audit_log where target_type='ACCOUNT_MERGE_REQUEST' and target_id=?
                """, String.class, id)).containsExactlyInAnyOrder("ACCOUNT_MERGE_INITIATE", "ACCOUNT_MERGE_VERIFY",
                "ACCOUNT_MERGE_CONFIRM", "ACCOUNT_MERGE_CONFIRM_FAILED", "ACCOUNT_MERGE_CONFIRM_FAILED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"owner", "coordinate", "revoked", "local", "disabled"})
    void conflictingRecordsOrLateCredentialRollBackEveryChange(String kind) {
        Pair pair = accounts();
        long id = approve(pair);
        String owner = pair.secondary();
        if (kind.equals("owner")) {
            owner = "outsider-" + pair.org();
            userAccountRepository.save(new UserAccount(owner, "Other", null, null));
        }
        String subject = kind.equals("coordinate") ? "other-" + pair.org() : pair.org();
        shadow(pair, owner, subject);
        switch (kind) {
            case "local" -> localCredentialRepository.save(new LocalCredential(pair.primary(), "additional-" + pair.org(), "hash"));
            case "revoked" -> jdbcTemplate.update("update external_identity set status = 'REVOKED' where subject_value = ?", subject);
            case "disabled" -> jdbcTemplate.update("update user_account set status = 'DISABLED' where id = ?", pair.secondary());
        }
        assertThatThrownBy(() -> mergeService.confirm(pair.primary(), id)).isInstanceOf(AuthFlowException.class)
                .hasMessage("error.auth.merge." + switch (kind) {
                    case "local" -> "localCredentialConflict";
                    case "disabled" -> "secondaryNotActive";
                    default -> "bindingConflict";
                });
        assertThat(jdbcTemplate.queryForObject("select user_id from external_identity where subject_value=? and version=0",
                String.class, subject)).isEqualTo(owner);
        assertThat(mergeRequestRepository.findById(id).orElseThrow().getStatus()).isEqualTo("VERIFIED");
        if (kind.equals("disabled")) {
            assertThat(userAccountRepository.findById(pair.secondary()).orElseThrow().getStatus()).isEqualTo(UserStatus.DISABLED);
        } else {
            assertUnchanged(pair);
        }
    }

    @Test
    void verifiedEmailAloneDoesNotTransferPublicIdentities() {
        String subject = UUID.randomUUID().toString();
        String email = subject + "@example.org";
        var first = bindingService.bindOrCreate(new OAuthClaims("github", subject, email, true, "First", Map.of()), UserStatus.ACTIVE);
        var other = bindingService.bindOrCreate(new OAuthClaims("gitlab", subject, email, true, "Second", Map.of()), UserStatus.ACTIVE);
        assertThat(first.userId()).isNotEqualTo(other.userId());
        assertThat(jdbcTemplate.queryForList("select user_id from identity_binding where subject=?", String.class, subject))
                .containsExactlyInAnyOrder(first.userId(), other.userId());
        assertThat(mergeService.overview(first.userId()).requests()).isEmpty();
    }

    @Test
    void concurrentInitiationReportsPendingConflictWithoutReplacingTheWinningRequest() throws Exception {
        Pair pair = accounts();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var loser = new TransactionTemplate(transactionManager).execute(status -> {
                mergeService.initiate(pair.primary(), pair.username());
                var waiting = pool.submit(() -> mergeService.initiate(pair.primary(), pair.username()));
                awaitBlockedTransaction();
                return waiting;
            });
            assertThatThrownBy(() -> loser.get(10, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(AuthFlowException.class).hasRootCauseMessage("error.auth.merge.pendingExists");
        }
        assertThat(mergeService.overview(pair.secondary()).requests()).singleElement()
                .satisfies(request -> assertThat(request.otherUserId()).isEqualTo(pair.primary()));
        assertUnchanged(pair);
    }

    private void awaitBlockedTransaction() {
        long holder = jdbcTemplate.queryForObject("select pg_backend_pid()", Long.class);
        org.awaitility.Awaitility.await().atMost(8, TimeUnit.SECONDS).until(() ->
                jdbcTemplate.queryForObject("select exists(select 1 from pg_stat_activity where ? = any(pg_blocking_pids(pid)))",
                        Boolean.class, holder));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void linkAndConfirmSerializeInEitherCommitOrder(boolean linkFirst) throws Exception {
        Pair pair = accounts();
        long id = approve(pair);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var loser = new TransactionTemplate(transactionManager).execute(status -> {
                if (linkFirst) identity(pair, pair.secondary());
                else mergeService.confirm(pair.primary(), id);
                Future<?> waiting = pool.submit(() -> {
                    if (linkFirst) mergeService.confirm(pair.primary(), id);
                    else identity(pair, pair.secondary());
                });
                awaitBlockedTransaction();
                return waiting;
            });
            assertThatThrownBy(() -> loser.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(linkFirst
                    ? AuthFlowException.class : org.springframework.dao.DataIntegrityViolationException.class);
        }
        assertThat(jdbcTemplate.queryForObject("select count(*) from external_identity where organization_id = ?",
                Integer.class, pair.org())).isEqualTo(linkFirst ? 1 : 0);
        if (linkFirst) assertUnchanged(pair);
        else assertThat(userAccountRepository.findById(pair.secondary()).orElseThrow().getStatus()).isEqualTo(UserStatus.MERGED);
    }

    @Test
    void secondaryAccountMustApproveBeforeInitiatorCanMerge() throws Exception {
        String suffix = UUID.randomUUID().toString();
        String primaryId = "merge-primary-" + suffix;
        String secondaryId = "merge-secondary-" + suffix;
        String secondaryUsername = "merge-" + suffix;
        userAccountRepository.save(new UserAccount(primaryId, "Primary", null, null));
        userAccountRepository.save(new UserAccount(secondaryId, "Secondary", null, null));
        localCredentialRepository.save(new LocalCredential(secondaryId, secondaryUsername, "hash"));
        String secondaryToken = apiTokenService.createToken(secondaryId, "secondary-automation", "[]").rawToken();
        String primaryToken = apiTokenService.createToken(primaryId, "primary-automation", "[]").rawToken();

        String initiateResponse = mockMvc.perform(post("/api/v1/account/merge/initiate")
                .with(authentication(auth(primaryId)))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(java.util.Map.of("secondaryIdentifier", secondaryUsername))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.verificationToken").doesNotExist())
            .andReturn().getResponse().getContentAsString();
        long requestId = objectMapper.readTree(initiateResponse).path("data").path("mergeRequestId").asLong();
        String requestBody = objectMapper.writeValueAsString(java.util.Map.of("mergeRequestId", requestId));

        mockMvc.perform(get("/api/v1/account/merge/requests/{id}", requestId)
                .with(authentication(auth(primaryId))))
            .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/account/merge/verify")
                .with(authentication(auth(primaryId))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(requestBody))
            .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/account/merge/requests/{id}", requestId)
                .with(authentication(auth(secondaryId))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.primaryUserId").value(primaryId));
        mockMvc.perform(post("/api/v1/account/merge/verify")
                .with(authentication(auth(secondaryId))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(requestBody))
            .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/account/merge/confirm")
                .with(authentication(auth(secondaryId))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(requestBody))
            .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/account/merge/confirm")
                .with(authentication(auth(primaryId))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(requestBody))
            .andExpect(status().isOk());

        assertThat(userAccountRepository.findById(secondaryId).orElseThrow().getStatus()).isEqualTo(UserStatus.MERGED);
        assertThat(localCredentialRepository.findByUsernameIgnoreCase(secondaryUsername).orElseThrow().getUserId())
            .isEqualTo(primaryId);
        assertThat(apiTokenService.validateToken(secondaryToken)).isEmpty();
        assertThat(apiTokenService.validateToken(primaryToken)).isPresent();
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + secondaryToken))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void directApiCallsCannotSpoofAnotherAccountOrBypassCsrf() throws Exception {
        String suffix = UUID.randomUUID().toString();
        String primaryId = "merge-primary-" + suffix;
        String secondaryId = "merge-secondary-" + suffix;
        String outsiderId = "merge-outsider-" + suffix;
        String secondaryUsername = "merge-" + suffix;
        userAccountRepository.save(new UserAccount(primaryId, "Primary", null, null));
        userAccountRepository.save(new UserAccount(secondaryId, "Secondary", null, null));
        userAccountRepository.save(new UserAccount(outsiderId, "Outsider", null, null));
        localCredentialRepository.save(new LocalCredential(secondaryId, secondaryUsername, "hash"));

        String initiateResponse = mockMvc.perform(post("/api/v1/account/merge/initiate")
                .with(authentication(auth(primaryId))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(java.util.Map.of(
                    "primaryUserId", outsiderId, "secondaryIdentifier", secondaryUsername))))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        long requestId = objectMapper.readTree(initiateResponse).path("data").path("mergeRequestId").asLong();
        AccountMergeRequest request = mergeRequestRepository.findById(requestId).orElseThrow();
        assertThat(request.getPrimaryUserId()).isEqualTo(primaryId);
        String spoofedBody = objectMapper.writeValueAsString(java.util.Map.of(
            "mergeRequestId", requestId, "secondaryUserId", secondaryId, "primaryUserId", primaryId));

        mockMvc.perform(get("/api/v1/account/merge/requests/{id}", requestId))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/account/merge/requests/{id}", requestId)
                .with(authentication(auth(outsiderId))))
            .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/account/merge/verify")
                .with(authentication(auth(outsiderId))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(spoofedBody))
            .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/account/merge/confirm")
                .with(authentication(auth(outsiderId))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(spoofedBody))
            .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/account/merge/cancel")
                .with(authentication(auth(outsiderId))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(spoofedBody))
            .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/account/merge/verify")
                .with(authentication(auth(secondaryId)))
                .contentType(MediaType.APPLICATION_JSON).content(spoofedBody))
            .andExpect(status().is4xxClientError());
        assertThat(mergeRequestRepository.findById(requestId).orElseThrow().getStatus())
            .isEqualTo(AccountMergeRequest.STATUS_PENDING);
    }

    @Test
    void expiredRequestCanBeReplacedUnderThePartialUniqueIndex() throws Exception {
        String suffix = UUID.randomUUID().toString();
        String primaryId = "merge-primary-" + suffix;
        String secondaryId = "merge-secondary-" + suffix;
        String secondaryUsername = "merge-" + suffix;
        userAccountRepository.save(new UserAccount(primaryId, "Primary", null, null));
        userAccountRepository.save(new UserAccount(secondaryId, "Secondary", null, null));
        localCredentialRepository.save(new LocalCredential(secondaryId, secondaryUsername, "hash"));
        AccountMergeRequest expired = mergeRequestRepository.save(new AccountMergeRequest(
            primaryId, secondaryId, null, Instant.now().minusSeconds(1)));

        Integer indexCount = jdbcTemplate.queryForObject(
            "select count(*) from pg_indexes where indexname = 'idx_merge_secondary_pending'", Integer.class);
        assertThat(indexCount).isEqualTo(1);

        String response = mockMvc.perform(post("/api/v1/account/merge/initiate")
                .with(authentication(auth(primaryId))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(java.util.Map.of("secondaryIdentifier", secondaryUsername))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.verificationToken").doesNotExist())
            .andReturn().getResponse().getContentAsString();
        long newRequestId = objectMapper.readTree(response).path("data").path("mergeRequestId").asLong();

        assertThat(newRequestId).isNotEqualTo(expired.getId());
        assertThat(mergeRequestRepository.findById(expired.getId()).orElseThrow().getStatus())
            .isEqualTo(AccountMergeRequest.STATUS_CANCELLED);
        assertThat(mergeRequestRepository.findById(newRequestId).orElseThrow().getStatus())
            .isEqualTo(AccountMergeRequest.STATUS_PENDING);
    }

    @Test
    void cancelAndConfirmCannotBothWin() throws Exception {
        String suffix = UUID.randomUUID().toString();
        String primaryId = "merge-primary-" + suffix;
        String secondaryId = "merge-secondary-" + suffix;
        String secondaryUsername = "merge-" + suffix;
        userAccountRepository.save(new UserAccount(primaryId, "Primary", null, null));
        userAccountRepository.save(new UserAccount(secondaryId, "Secondary", null, null));
        localCredentialRepository.save(new LocalCredential(secondaryId, secondaryUsername, "hash"));
        AccountMergeRequest request = new AccountMergeRequest(
            primaryId, secondaryId, null, Instant.now().plusSeconds(1800));
        request.setStatus(AccountMergeRequest.STATUS_VERIFIED);
        long requestId = mergeRequestRepository.save(request).getId();

        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> lockHolder = executor.submit(() -> new TransactionTemplate(transactionManager).execute(status -> {
                jdbcTemplate.execute("set local lock_timeout = '5s'");
                jdbcTemplate.queryForObject(
                    "select id from account_merge_request where id = ? for update", Long.class, requestId);
                locked.countDown();
                try {
                    releaseLock.await();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(exception);
                }
                return null;
            }));
            if (!locked.await(10, TimeUnit.SECONDS)) {
                releaseLock.countDown();
                lockHolder.cancel(true);
                throw new AssertionError("Could not acquire the fixture row lock");
            }
            Future<Boolean> confirm = executor.submit(() -> {
                start.await();
                try {
                    mergeService.confirm(primaryId, requestId);
                    return true;
                } catch (com.iflytek.skillhub.auth.exception.AuthFlowException expected) {
                    return false;
                }
            });
            Future<Boolean> cancel = executor.submit(() -> {
                start.await();
                try {
                    mergeService.cancel(secondaryId, requestId);
                    return true;
                } catch (com.iflytek.skillhub.auth.exception.AuthFlowException expected) {
                    return false;
                }
            });
            start.countDown();
            int waiting = 0;
            try {
                for (int attempt = 0; attempt < 50 && waiting < 2; attempt++) {
                    waiting = jdbcTemplate.queryForObject(
                        "select count(*) from pg_stat_activity where wait_event_type = 'Lock' "
                            + "and query like '%account_merge_request%'", Integer.class);
                    if (waiting < 2) {
                        Thread.sleep(100);
                    }
                }
                assertThat(waiting).isGreaterThanOrEqualTo(2);
            } finally {
                releaseLock.countDown();
            }
            lockHolder.get();
            assertThat(confirm.get()).isNotEqualTo(cancel.get());
        }

        String finalStatus = mergeRequestRepository.findById(requestId).orElseThrow().getStatus();
        String credentialOwner = localCredentialRepository.findByUsernameIgnoreCase(secondaryUsername)
            .orElseThrow().getUserId();
        if (AccountMergeRequest.STATUS_COMPLETED.equals(finalStatus)) {
            assertThat(userAccountRepository.findById(secondaryId).orElseThrow().getStatus())
                .isEqualTo(UserStatus.MERGED);
            assertThat(credentialOwner).isEqualTo(primaryId);
        } else {
            assertThat(finalStatus).isEqualTo(AccountMergeRequest.STATUS_CANCELLED);
            assertThat(userAccountRepository.findById(secondaryId).orElseThrow().getStatus())
                .isEqualTo(UserStatus.ACTIVE);
            assertThat(credentialOwner).isEqualTo(secondaryId);
        }
    }

    @Test
    void twoApprovedDestinationsCannotBothMergeTheSameAccount() throws Exception {
        String suffix = UUID.randomUUID().toString();
        String firstPrimaryId = "merge-first-" + suffix;
        String secondPrimaryId = "merge-second-" + suffix;
        String secondaryId = "merge-secondary-" + suffix;
        String secondaryUsername = "merge-" + suffix;
        userAccountRepository.save(new UserAccount(firstPrimaryId, "First", null, null));
        userAccountRepository.save(new UserAccount(secondPrimaryId, "Second", null, null));
        userAccountRepository.save(new UserAccount(secondaryId, "Secondary", null, null));
        localCredentialRepository.save(new LocalCredential(secondaryId, secondaryUsername, "hash"));
        AccountMergeRequest first = new AccountMergeRequest(
            firstPrimaryId, secondaryId, null, Instant.now().plusSeconds(1800));
        first.setStatus(AccountMergeRequest.STATUS_VERIFIED);
        AccountMergeRequest second = new AccountMergeRequest(
            secondPrimaryId, secondaryId, null, Instant.now().plusSeconds(1800));
        second.setStatus(AccountMergeRequest.STATUS_VERIFIED);
        long firstId = mergeRequestRepository.save(first).getId();
        long secondId = mergeRequestRepository.save(second).getId();

        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> lockHolder = executor.submit(() -> new TransactionTemplate(transactionManager).execute(status -> {
                jdbcTemplate.execute("set local lock_timeout = '5s'");
                jdbcTemplate.queryForObject(
                    "select id from user_account where id = ? for update", String.class, secondaryId);
                locked.countDown();
                try {
                    releaseLock.await();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(exception);
                }
                return null;
            }));
            if (!locked.await(10, TimeUnit.SECONDS)) {
                releaseLock.countDown();
                lockHolder.cancel(true);
                throw new AssertionError("Could not acquire the account row lock");
            }
            Future<Boolean> firstConfirm = executor.submit(() -> confirmOrReject(firstPrimaryId, firstId));
            Future<Boolean> secondConfirm = executor.submit(() -> confirmOrReject(secondPrimaryId, secondId));
            int waiting = 0;
            try {
                for (int attempt = 0; attempt < 50 && waiting < 2; attempt++) {
                    waiting = jdbcTemplate.queryForObject(
                        "select count(*) from pg_stat_activity where wait_event_type = 'Lock' "
                            + "and query like '%user_account%'", Integer.class);
                    if (waiting < 2) {
                        Thread.sleep(100);
                    }
                }
                assertThat(waiting).isGreaterThanOrEqualTo(2);
            } finally {
                releaseLock.countDown();
            }
            lockHolder.get();
            assertThat(firstConfirm.get()).isNotEqualTo(secondConfirm.get());
        }

        String winner = localCredentialRepository.findByUsernameIgnoreCase(secondaryUsername)
            .orElseThrow().getUserId();
        assertThat(winner).isIn(firstPrimaryId, secondPrimaryId);
        assertThat(userAccountRepository.findById(secondaryId).orElseThrow().getMergedToUserId())
            .isEqualTo(winner);
        assertThat(List.of(firstId, secondId).stream()
            .filter(id -> AccountMergeRequest.STATUS_COMPLETED.equals(
                mergeRequestRepository.findById(id).orElseThrow().getStatus())).count()).isEqualTo(1);
    }

    private boolean confirmOrReject(String primaryUserId, long requestId) {
        try {
            mergeService.confirm(primaryUserId, requestId);
            return true;
        } catch (com.iflytek.skillhub.auth.exception.AuthFlowException expected) {
            return false;
        }
    }

    @Test
    void secondaryCancellationAfterApprovalBlocksConfirmation() throws Exception {
        String suffix = UUID.randomUUID().toString();
        String primaryId = "merge-primary-" + suffix;
        String secondaryId = "merge-secondary-" + suffix;
        String secondaryUsername = "merge-" + suffix;
        userAccountRepository.save(new UserAccount(primaryId, "Primary", null, null));
        userAccountRepository.save(new UserAccount(secondaryId, "Secondary", null, null));
        localCredentialRepository.save(new LocalCredential(secondaryId, secondaryUsername, "hash"));
        AccountMergeRequest request = mergeRequestRepository.save(new AccountMergeRequest(
            primaryId, secondaryId, null, Instant.now().plusSeconds(1800)));
        String body = objectMapper.writeValueAsString(java.util.Map.of("mergeRequestId", request.getId()));

        mockMvc.perform(post("/api/v1/account/merge/verify")
                .with(authentication(auth(secondaryId))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/account/merge/cancel")
                .with(authentication(auth(secondaryId))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/account/merge/confirm")
                .with(authentication(auth(primaryId))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isBadRequest());

        assertThat(mergeRequestRepository.findById(request.getId()).orElseThrow().getStatus())
            .isEqualTo(AccountMergeRequest.STATUS_CANCELLED);
        assertThat(userAccountRepository.findById(secondaryId).orElseThrow().getStatus())
            .isEqualTo(UserStatus.ACTIVE);
        assertThat(localCredentialRepository.findByUsernameIgnoreCase(secondaryUsername).orElseThrow().getUserId())
            .isEqualTo(secondaryId);
    }

    private static UsernamePasswordAuthenticationToken auth(String userId) {
        PlatformPrincipal principal = new PlatformPrincipal(userId, userId, null, "", "local", Set.of());
        return new UsernamePasswordAuthenticationToken(principal, null, List.of());
    }
}
