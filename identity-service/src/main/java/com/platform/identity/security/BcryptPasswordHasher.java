package com.platform.identity.security;

import com.platform.identity.domain.port.PasswordHasher;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.UUID;

/** BCrypt with a configurable cost (production 12). Neither passwords nor hashes are ever logged. */
public class BcryptPasswordHasher implements PasswordHasher {

    public static final int DEFAULT_STRENGTH = 12;

    private final BCryptPasswordEncoder encoder;
    private final String dummyHash;

    public BcryptPasswordHasher(int strength) {
        this.encoder = new BCryptPasswordEncoder(strength);
        this.dummyHash = encoder.encode(UUID.randomUUID().toString());
    }

    @Override
    public String hash(String rawPassword) {
        return encoder.encode(rawPassword);
    }

    @Override
    public boolean matches(String rawPassword, String hash) {
        return encoder.matches(rawPassword, hash);
    }

    @Override
    public boolean matchesAgainstDummy(String rawPassword) {
        encoder.matches(rawPassword, dummyHash);
        return false;
    }
}
