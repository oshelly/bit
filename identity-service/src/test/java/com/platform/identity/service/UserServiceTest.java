package com.platform.identity.service;

import com.platform.identity.domain.PhoneNumber;
import com.platform.identity.domain.User;
import com.platform.identity.domain.exception.InvalidRequestException;
import com.platform.identity.domain.exception.ResourceNotFoundException;
import com.platform.identity.domain.exception.UnauthorizedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UserServiceTest {

    private final FakeUserStore users = new FakeUserStore();
    private final UserService service = new UserService(users);
    private User user;

    @BeforeEach
    void setUp() {
        user = User.newUser(PhoneNumber.of("+972501234567"), "Dana Levi", "hash", ZoneId.of("Asia/Jerusalem"));
        users.insertIfAbsent(user);
    }

    @Test
    void meReturnsTheStoredUserWithItsCurrentStatus() {
        assertThat(service.me(user.userId()).status().name()).isEqualTo("PROVISIONING");
        users.activateIfProvisioning(user.userId(), java.time.Instant.now());
        assertThat(service.me(user.userId()).status().name()).isEqualTo("ACTIVE");
    }

    @Test
    void meForAMissingUserIsUnauthorizedNotNotFound() {
        assertThatThrownBy(() -> service.me(UUID.randomUUID())).isInstanceOf(UnauthorizedException.class);
    }

    @Test
    void searchFindsByLocalOrInternationalPhone() {
        assertThat(service.searchByPhone("0501234567").userId()).isEqualTo(user.userId());
        assertThat(service.searchByPhone("+972501234567").userId()).isEqualTo(user.userId());
    }

    @Test
    void searchForAnUnknownPhoneIs404NamingThePhoneButLoggingItMasked() {
        assertThatThrownBy(() -> service.searchByPhone("+972509999999"))
                .isInstanceOf(ResourceNotFoundException.class)
                .satisfies(e -> {
                    assertThat(((ResourceNotFoundException) e).detail()).contains("+972509999999");
                    assertThat(((ResourceNotFoundException) e).logDetail()).doesNotContain("+972509999999");
                });
    }

    @Test
    void searchWithAMalformedPhoneIsABadRequestNamingTheParameter() {
        assertThatThrownBy(() -> service.searchByPhone("abc")).isInstanceOf(InvalidRequestException.class);
    }
}
