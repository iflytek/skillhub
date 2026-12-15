package com.iflytek.skillhub.auth.connection.secret;

import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;

/** Separate purpose and authenticated binding for a directory read account. */
@Service
public class DirectorySecretEnvelope {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final EnterpriseSecretEnvelopeProperties keys;

    public DirectorySecretEnvelope(EnterpriseSecretEnvelopeProperties keys) {
        this.keys = keys;
    }

    public record Sealed(String keyId, byte[] nonce, byte[] ciphertext) {}

    public Sealed seal(String org, String id, long version, String password) {
        byte[] nonce = new byte[12];
        RANDOM.nextBytes(nonce);
        String keyId = keys.getActiveKeyId();
        byte[] input = password.getBytes(StandardCharsets.UTF_8);
        try {
            return new Sealed(keyId, nonce, transform(Cipher.ENCRYPT_MODE, org, id, version, keyId, nonce, input));
        } finally {
            Arrays.fill(input, (byte) 0);
        }
    }

    public String open(String org, String id, long version, Sealed value) {
        byte[] bytes = transform(Cipher.DECRYPT_MODE, org, id, version, value.keyId(), value.nonce(), value.ciphertext());
        try {
            return new String(bytes, StandardCharsets.UTF_8);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private byte[] transform(int mode, String org, String id, long version, String keyId, byte[] nonce, byte[] bytes) {
        byte[] key = null;
        try {
            key = keys.key(keyId);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(LoginConnectionSecretService.bindingContext(org, id, version, keyId, "ldap-sync-read"));
            return cipher.doFinal(bytes);
        } catch (GeneralSecurityException | IllegalStateException unavailable) {
            throw new DomainConflictException("error.loginConnection.secret.unavailable");
        } finally {
            if (key != null) Arrays.fill(key, (byte) 0);
        }
    }
}
