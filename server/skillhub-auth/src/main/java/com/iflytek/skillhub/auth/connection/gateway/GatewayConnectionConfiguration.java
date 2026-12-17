package com.iflytek.skillhub.auth.connection.gateway;

import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/** Immutable trust coordinates. Rotation is an explicit, bounded overlap of pinned verification keys. */
public record GatewayConnectionConfiguration(String issuer, String audience, String loginUrl, List<Key> keys) {
    private static final Pattern KID = Pattern.compile("[A-Za-z0-9._-]{1,128}");
    private static final Pattern PATH = Pattern.compile("(?:/(?!\\.{1,2}(?:/|$))[A-Za-z0-9_~.-]+)*/?");

    public record Key(String kid, String publicKey, Instant expiresAt) {
        RSAPublicKey decode() {
            if (kid == null || !KID.matcher(kid).matches() || publicKey == null || publicKey.length() > 2048
                    || expiresAt == null) {
                throw invalid();
            }
            try {
                var spec = new X509EncodedKeySpec(Base64.getDecoder().decode(publicKey));
                var key = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(spec);
                if (key.getModulus().bitLength() < 2048 || key.getModulus().bitLength() > 4096
                        || !Base64.getEncoder().encodeToString(key.getEncoded()).equals(publicKey)) {
                    throw invalid();
                }
                return key;
            } catch (GeneralSecurityException | IllegalArgumentException invalidKey) {
                throw invalid();
            }
        }
        @Override public String toString() { return "Key[redacted]"; }
    }

    public void validate(Instant now, boolean draft) {
        https(issuer);
        https(loginUrl);
        if (audience == null || audience.isBlank() || audience.length() > 256 || !audience.equals(audience.strip())
                || audience.codePoints().anyMatch(Character::isISOControl) || keys == null || keys.isEmpty() || keys.size() > 2) {
            throw invalid();
        }
        var ids = new HashSet<String>();
        var material = new HashSet<String>();
        boolean live = false;
        for (Key key : keys) {
            if (key == null || !ids.add(key.kid()) || !material.add(key.publicKey())) {
                throw invalid();
            }
            if (draft) {
                key.decode();
                if (!now.isBefore(key.expiresAt())) {
                    throw invalid();
                }
            }
            live |= now.isBefore(key.expiresAt());
        }
        if (!live) {
            throw invalid();
        }
    }

    static URI https(String value) {
        if (value != null && value.length() <= 1024) {
            try {
                URI uri = URI.create(value);
                if ("https".equals(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null
                        && uri.getPort() != 0 && uri.getPort() <= 65535 && uri.getRawQuery() == null
                        && uri.getRawFragment() == null && PATH.matcher(uri.getRawPath()).matches()) {
                    return uri;
                }
            } catch (IllegalArgumentException malformed) {
                throw invalid();
            }
        }
        throw invalid();
    }

    public String origin() {
        URI uri = https(loginUrl);
        return "https://" + uri.getHost().toLowerCase(java.util.Locale.ROOT)
                + (uri.getPort() == -1 || uri.getPort() == 443 ? "" : ":" + uri.getPort());
    }

    static DomainBadRequestException invalid() {
        return new DomainBadRequestException("error.loginConnection.gateway.invalidConfiguration");
    }
}
