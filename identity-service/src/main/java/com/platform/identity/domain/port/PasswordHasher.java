package com.platform.identity.domain.port;

public interface PasswordHasher {

    String hash(String rawPassword);

    boolean matches(String rawPassword, String hash);

    /**
     * Spends the same CPU time as {@link #matches} against a throw-away hash and returns false. Used when the account
     * does not exist, so an unknown phone number cannot be told apart from a wrong password by timing.
     */
    boolean matchesAgainstDummy(String rawPassword);
}
