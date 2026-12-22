package com.platform.identity.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BcryptPasswordHasherTest {

    @Test
    void productionStrengthIsTwelve() {
        assertThat(BcryptPasswordHasher.DEFAULT_STRENGTH).isEqualTo(12);
        String hash = new BcryptPasswordHasher(BcryptPasswordHasher.DEFAULT_STRENGTH).hash("correct horse battery");
        assertThat(hash).startsWith("$2a$12$");
    }

    @Test
    void matchesOnlyTheOriginalPasswordAndSaltsEveryHash() {
        BcryptPasswordHasher hasher = new BcryptPasswordHasher(4);
        String first = hasher.hash("s3cret-pass");
        String second = hasher.hash("s3cret-pass");

        assertThat(first).isNotEqualTo(second).doesNotContain("s3cret-pass");
        assertThat(hasher.matches("s3cret-pass", first)).isTrue();
        assertThat(hasher.matches("s3cret-pasS", first)).isFalse();
        assertThat(hasher.matches("s3cret-pass", "not-a-bcrypt-hash")).isFalse();
    }

    @Test
    void dummyMatchAlwaysFailsWithoutThrowing() {
        BcryptPasswordHasher hasher = new BcryptPasswordHasher(4);
        assertThat(hasher.matchesAgainstDummy("anything at all")).isFalse();
    }

    @Test
    void strengthBelowTheBcryptMinimumIsRejected() {
        assertThatThrownBy(() -> new BcryptPasswordHasher(3)).isInstanceOf(IllegalArgumentException.class);
    }
}
