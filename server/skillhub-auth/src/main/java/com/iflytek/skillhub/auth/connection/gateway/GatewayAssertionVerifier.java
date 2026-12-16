package com.iflytek.skillhub.auth.connection.gateway;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.Set;

/** Strict compact JWS profile. Request headers and claims cannot select an algorithm, trust URL or key source. */
public final class GatewayAssertionVerifier {
    private static final ObjectMapper JSON = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> HEADERS = Set.of("alg", "kid", "typ");
    public static final int MAX_LENGTH = 8192;
    private GatewayAssertionVerifier() {}

    public static Verified verify(GatewayConnectionConfiguration config, String origin, String nonce,
                                  String compact, Instant now) {
        if (!config.origin().equals(origin) || nonce == null || nonce.isBlank() || compact == null
                || compact.length() > MAX_LENGTH || compact.contains("=")) {
            throw denied();
        }
        String[] parts = compact.split("\\.", 4);
        if (parts.length != 3) {
            throw denied();
        }
        try {
            var decoder = Base64.getUrlDecoder();
            var header = JSON.readTree(decoder.decode(parts[0]));
            if (header == null || !"RS256".equals(header.path("alg").textValue())
                    || (header.has("typ") && !"JWT".equals(header.path("typ").textValue()))) {
                throw denied();
            }
            var fields = header.fieldNames();
            while (fields.hasNext()) {
                if (!HEADERS.contains(fields.next())) {
                    throw denied();
                }
            }
            String kid = text(header, "kid");
            var key = config.keys().stream().filter(k -> kid.equals(k.kid()) && now.isBefore(k.expiresAt()))
                    .findFirst().orElseThrow(GatewayAssertionVerifier::denied);
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(key.decode());
            verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            if (!verifier.verify(decoder.decode(parts[2]))) {
                throw denied();
            }
            var claims = JSON.readTree(decoder.decode(parts[1]));
            if (claims == null || !config.issuer().equals(text(claims, "iss"))
                    || !config.audience().equals(text(claims, "aud")) || !nonce.equals(text(claims, "nonce"))) {
                throw denied();
            }
            long issued = seconds(claims, "iat");
            long expires = seconds(claims, "exp");
            long current = now.getEpochSecond();
            if (issued > current || issued < current - 120 || expires <= current || expires > issued + 120
                    || (claims.has("nbf") && seconds(claims, "nbf") > current)) {
                throw denied();
            }
            return new Verified(subject(text(claims, "sub")).value(), text(claims, "jti"),
                    Instant.ofEpochSecond(expires), key.expiresAt());
        } catch (GeneralSecurityException | IOException | IllegalArgumentException invalid) {
            throw denied();
        }
    }

    public static SubjectRef subject(String value) {
        if (value == null || !value.equals(value.strip()) || value.codePoints().anyMatch(cp -> Character.getType(cp) == Character.FORMAT)) {
            throw new IllegalArgumentException("Invalid gateway subject");
        }
        return new SubjectRef(SubjectType.GATEWAY, value);
    }

    private static long seconds(JsonNode claims, String name) {
        var value = claims.path(name);
        if (!value.isIntegralNumber() || !value.canConvertToLong()) {
            throw denied();
        }
        return value.longValue();
    }

    private static String text(JsonNode object, String field) {
        String value = object.path(field).textValue();
        if (value == null || value.isBlank() || value.length() > 1024 || value.codePoints().anyMatch(Character::isISOControl)) {
            throw denied();
        }
        return value;
    }

    private static DomainBadRequestException denied() {
        return new DomainBadRequestException("error.auth.enterprise.gatewayUnavailable");
    }

    public record Verified(String subject, String id, Instant expiresAt, Instant keyExpiresAt) {
        @Override public String toString() { return "Verified[redacted]"; }
    }
}
