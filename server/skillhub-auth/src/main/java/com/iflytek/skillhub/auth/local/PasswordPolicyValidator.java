package com.iflytek.skillhub.auth.local;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Validates new local-account passwords against length, encoder storage and character diversity
 * rules. Verification of existing credentials does not use this policy.
 */
@Component
public class PasswordPolicyValidator {

    private static final int MIN_LENGTH = 8;
    /** BCrypt stores at most 72 bytes; longer inputs cannot be encoded or verified. */
    public static final int MAX_BYTES = 72;
    private static final int MIN_CHAR_TYPES = 3;

    /** True when the password cannot be stored by the current encoder. */
    public static boolean exceedsStorageLimit(String password) {
        return password != null
                && password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_BYTES;
    }

    public List<String> validate(String password) {
        List<String> errors = new ArrayList<>();
        if (password == null || password.length() < MIN_LENGTH) {
            errors.add("error.auth.local.password.tooShort");
            return errors;
        }
        if (exceedsStorageLimit(password)) {
            errors.add("error.auth.local.password.tooLong");
            return errors;
        }

        int typeCount = 0;
        if (password.chars().anyMatch(Character::isLowerCase)) {
            typeCount++;
        }
        if (password.chars().anyMatch(Character::isUpperCase)) {
            typeCount++;
        }
        if (password.chars().anyMatch(Character::isDigit)) {
            typeCount++;
        }
        if (password.chars().anyMatch(ch -> !Character.isLetterOrDigit(ch))) {
            typeCount++;
        }
        if (typeCount < MIN_CHAR_TYPES) {
            errors.add("error.auth.local.password.tooWeak");
        }
        return errors;
    }
}
