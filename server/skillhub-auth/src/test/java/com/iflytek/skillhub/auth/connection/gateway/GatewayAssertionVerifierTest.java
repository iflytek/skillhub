package com.iflytek.skillhub.auth.connection.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.iflytek.skillhub.auth.connection.gateway.GatewayConnectionConfiguration.Key;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class GatewayAssertionVerifierTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-03-01T12:00:00Z");
    private static final String ORIGIN = "https://gateway.example:8443";
    private static KeyPair oldPair, newPair;
    private static Key oldKey, newKey;

    @BeforeAll
    static void keys() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        oldPair = generator.generateKeyPair();
        newPair = generator.generateKeyPair();
        oldKey = key("old", oldPair, 30);
        newKey = key("new", newPair, 3600);
    }

    @Test
    void overlappingPinsExpireIndependentlyAndRemovalIsImmediate() throws Exception {
        var overlap = config(oldKey, newKey);
        overlap.validate(NOW, true);
        String before = signed(header("old"), claims(), oldPair);
        String after = signed(header("new"), claims(), newPair);
        assertThat(verify(overlap, before, NOW).subject()).isEqualTo("Employee-872");
        assertThat(verify(overlap, after, NOW.plusSeconds(30)).id()).isEqualTo("unique-id");
        assertThatThrownBy(() -> verify(overlap, before, NOW.plusSeconds(30))).isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> verify(config(newKey), before, NOW)).isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> config(oldKey, oldKey).validate(NOW, true)).isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> config(key("new", newPair, 0)).validate(NOW, true)).isInstanceOf(DomainBadRequestException.class);
    }

    @Test
    void validSignaturesCannotOverrideTheApplicationOriginOrChallenge() throws Exception {
        long now = NOW.getEpochSecond();
        for (ObjectNode invalid : List.of(claims().put("iss", ORIGIN + "/another"), claims().put("aud", "other"),
                claims().put("sub", "  "), claims().put("nonce", "another"), claims().put("iat", now + 1),
                claims().put("exp", now), claims().put("exp", now + 121), claims().put("nbf", now + 1),
                claims().put("iat", "1234"), claims().put("jti", ""))) {
            rejected(header("new"), invalid, newPair);
        }
        for (String required : List.of("iss", "aud", "sub", "iat", "exp", "nonce", "jti")) {
            var missing = claims();
            missing.remove(required);
            rejected(header("new"), missing, newPair);
        }
        var multiple = claims();
        multiple.putArray("aud").add("app").add("other");
        rejected(header("new"), multiple, newPair);
        String token = signed(header("new"), claims(), newPair);
        for (String origin : new String[] {null, "null", "https://gateway.example", ORIGIN + "/"}) {
            assertThatThrownBy(() -> GatewayAssertionVerifier.verify(config(newKey), origin, "challenge", token, NOW))
                    .isInstanceOf(DomainBadRequestException.class);
        }
    }

    @Test
    void rejectsAlgorithmConfusionKeySubstitutionAndTampering() throws Exception {
        rejected(header("new"), claims(), oldPair);
        rejected(header("unknown"), claims(), newPair);
        rejected(header("new").put("alg", "none"), claims(), newPair);
        rejected(header("new").put("alg", "HS256"), claims(), newPair);
        rejected(header("new").put("jku", "https://untrusted.example/keys"), claims(), newPair);
        rejected(header("new").put("typ", "at+jwt"), claims(), newPair);
    }

    private static Key key(String kid, KeyPair pair, int seconds) {
        return new Key(kid, Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()), NOW.plusSeconds(seconds));
    }

    private static GatewayConnectionConfiguration config(Key... keys) {
        return new GatewayConnectionConfiguration(ORIGIN, "app", ORIGIN + "/login", List.of(keys));
    }

    private static GatewayAssertionVerifier.Verified verify(GatewayConnectionConfiguration config, String token, Instant now) {
        return GatewayAssertionVerifier.verify(config, ORIGIN, "challenge", token, now);
    }

    private static void rejected(ObjectNode header, ObjectNode claims, KeyPair pair) throws Exception {
        String token = signed(header, claims, pair);
        assertThatThrownBy(() -> verify(config(newKey), token, NOW)).isInstanceOf(DomainBadRequestException.class)
                .hasMessageNotContaining("Employee-872").hasMessageNotContaining(token);
    }

    private static ObjectNode header(String kid) {
        return JSON.createObjectNode().put("typ", "JWT").put("alg", "RS256").put("kid", kid);
    }

    private static ObjectNode claims() {
        return JSON.createObjectNode().put("iss", ORIGIN).put("aud", "app").put("sub", "Employee-872")
                .put("nonce", "challenge").put("jti", "unique-id").put("iat", NOW.getEpochSecond())
                .put("exp", NOW.getEpochSecond() + 90).put("role", "SUPER_ADMIN");
    }

    private static String signed(ObjectNode header, ObjectNode claims, KeyPair pair) throws Exception {
        var encoder = Base64.getUrlEncoder().withoutPadding();
        String data = encoder.encodeToString(JSON.writeValueAsBytes(header)) + "." + encoder.encodeToString(JSON.writeValueAsBytes(claims));
        var signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(pair.getPrivate());
        signer.update(data.getBytes(StandardCharsets.US_ASCII));
        return data + "." + encoder.encodeToString(signer.sign());
    }
}
