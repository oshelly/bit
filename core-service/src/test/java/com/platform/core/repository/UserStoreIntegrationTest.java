package com.platform.core.repository;

import com.platform.core.AbstractIntegrationTest;
import com.platform.core.UserFixture;
import com.platform.core.domain.PhoneNumber;
import com.platform.core.domain.User;
import com.platform.core.domain.port.UserStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.ZoneId;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class UserStoreIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private UserStore users;

    private static User user(String phone) {
        return User.newUser(PhoneNumber.of(phone), "Dana Levi", "hash-value", ZoneId.of("Asia/Tokyo"));
    }

    @Test
    void insertsThenFindsByIdAndPhone() {
        String phone = UserFixture.randomPhone();
        User created = user(phone);

        assertThat(users.insertIfAbsent(created)).isTrue();

        User byId = users.findById(created.userId()).orElseThrow();
        assertThat(byId.phoneNumber()).isEqualTo(PhoneNumber.of(phone));
        assertThat(byId.fullName()).isEqualTo("Dana Levi");
        assertThat(byId.timeZone()).isEqualTo(ZoneId.of("Asia/Tokyo"));
        assertThat(byId.passwordHash()).isEqualTo("hash-value");
        assertThat(byId.createdAt()).isNotNull();
        assertThat(users.findByPhone(PhoneNumber.of(phone)).orElseThrow().userId()).isEqualTo(created.userId());
    }

    @Test
    void secondInsertOfTheSamePhoneIsANoOp() {
        String phone = UserFixture.randomPhone();
        User first = user(phone);
        assertThat(users.insertIfAbsent(first)).isTrue();

        assertThat(users.insertIfAbsent(user(phone))).isFalse();
        assertThat(users.findByPhone(PhoneNumber.of(phone)).orElseThrow().userId()).isEqualTo(first.userId());
    }

    @Test
    void unknownLookupsAreEmpty() {
        assertThat(users.findById(UUID.randomUUID())).isEmpty();
        assertThat(users.findByPhone(PhoneNumber.of(UserFixture.randomPhone()))).isEmpty();
    }

    @Test
    void userToStringNeverContainsThePasswordHashOrFullPhone() {
        User created = user(UserFixture.randomPhone());
        assertThat(created.toString()).doesNotContain("hash-value").doesNotContain(created.phoneNumber().value());
    }
}
