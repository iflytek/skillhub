package com.iflytek.skillhub.auth.oauth;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class GitLabClaimsExtractorTest {

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "null"})
    void confirmedEmailCannotReplaceInvalidStableId(String id) {
        GitLabClaimsExtractor extractor = new GitLabClaimsExtractor(RestClient.builder());
        DefaultOAuth2User user = new DefaultOAuth2User(java.util.List.of(), Map.of(
                "id", id, "username", "alice", "email", "alice@gitlab.example",
                "confirmed_at", "2026-04-16T08:00:00Z"), "username");

        assertThatThrownBy(() -> extractor.extract(userRequest(), user))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class,
                        failure -> assertThat(failure.getError().getErrorCode()).isEqualTo("missing_subject"));
    }

    @Test
    void extract_marksProfileEmailVerifiedWhenConfirmedAtPresent() {
        RestClient.Builder restClientBuilder = RestClient.builder();
        GitLabClaimsExtractor extractor = new GitLabClaimsExtractor(restClientBuilder);

        OAuthClaims claims = extractor.extract(
                userRequest(),
                new DefaultOAuth2User(
                        java.util.List.of(),
                        Map.of(
                                "id", 42,
                                "username", "alice",
                                "email", "alice@gitlab.example",
                                "confirmed_at", "2026-04-16T08:00:00Z"
                        ),
                        "username"
                )
        );

        assertThat(claims.email()).isEqualTo("alice@gitlab.example");
        assertThat(claims.emailVerified()).isTrue();
        assertThat(claims.providerLogin()).isEqualTo("alice");
    }

    @Test
    void extract_loadsConfirmedEmailFromEmailListWhenProfileEmailIsUnconfirmed() {
        RestClient.Builder restClientBuilder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restClientBuilder).build();
        server.expect(requestTo("https://gitlab.example.com/api/v4/user/emails"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer token-123"))
                .andRespond(withSuccess(
                        """
                        [
                          {"email":"alice@gitlab.example","confirmed_at":"2026-04-16T08:00:00Z"},
                          {"email":"alice+pending@gitlab.example","confirmed_at":null}
                        ]
                        """,
                        MediaType.APPLICATION_JSON
                ));
        GitLabClaimsExtractor extractor = new GitLabClaimsExtractor(restClientBuilder);

        OAuthClaims claims = extractor.extract(
                userRequest(),
                new DefaultOAuth2User(
                        java.util.List.of(),
                        Map.of(
                                "id", 42,
                                "username", "alice",
                                "email", "alice+pending@gitlab.example"
                        ),
                        "username"
                )
        );

        assertThat(claims.email()).isEqualTo("alice@gitlab.example");
        assertThat(claims.emailVerified()).isTrue();
        server.verify();
    }

    @Test
    void extract_logsPresenceFlagsWithoutSubjectUsernameOrEmailValues() {
        RestClient.Builder restClientBuilder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restClientBuilder).build();
        server.expect(requestTo("https://gitlab.example.com/api/v4/user/emails"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).body("private-vendor-error alice@gitlab.example"));
        GitLabClaimsExtractor extractor = new GitLabClaimsExtractor(restClientBuilder);
        Logger logger = (Logger) LoggerFactory.getLogger(GitLabClaimsExtractor.class);
        Level previousLevel = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.setLevel(Level.DEBUG);
        logger.addAppender(appender);
        try {
            extractor.extract(
                    userRequest(),
                    new DefaultOAuth2User(
                            java.util.List.of(),
                            Map.of(
                                    "id", "gitlab-subject-42",
                                    "username", "alice-sensitive",
                                    "email", "alice@gitlab.example",
                                    "confirmed_at", "2026-04-16T08:00:00Z"
                            ),
                            "username"
                    )
            );
            OAuthClaims unconfirmed = extractor.extract(userRequest(), new DefaultOAuth2User(
                    java.util.List.of(), Map.of("id", 42, "username", "alice-sensitive"), "username"));
            assertThat(unconfirmed.emailVerified()).isFalse();
            server.verify();
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(previousLevel);
            appender.stop();
        }

        String logged = appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .collect(java.util.stream.Collectors.joining("\n"));
        assertThat(logged).contains("subjectPresent=true", "usernamePresent=true", "emailPresent=true");
        assertThat(logged)
                .doesNotContain("private-vendor-error")
                .doesNotContain("gitlab-subject-42")
                .doesNotContain("alice-sensitive")
                .doesNotContain("alice@gitlab.example");
    }

    private OAuth2UserRequest userRequest() {
        ClientRegistration registration = ClientRegistration.withRegistrationId("gitlab")
                .clientId("client-id")
                .clientSecret("client-secret")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .scope("read_user", "email")
                .authorizationUri("https://gitlab.example.com/oauth/authorize")
                .tokenUri("https://gitlab.example.com/oauth/token")
                .userInfoUri("https://gitlab.example.com/api/v4/user")
                .userNameAttributeName("username")
                .clientName("GitLab")
                .build();
        OAuth2AccessToken accessToken = new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER,
                "token-123",
                Instant.now(),
                Instant.now().plusSeconds(3600)
        );
        return new OAuth2UserRequest(registration, accessToken);
    }
}
