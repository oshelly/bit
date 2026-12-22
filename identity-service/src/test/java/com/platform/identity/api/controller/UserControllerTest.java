package com.platform.identity.api.controller;

import com.platform.identity.domain.PhoneNumber;
import com.platform.identity.domain.User;
import com.platform.identity.domain.UserStatus;
import com.platform.identity.domain.exception.ResourceNotFoundException;
import com.platform.identity.domain.exception.UnauthorizedException;
import com.platform.identity.domain.port.TokenIssuer;
import com.platform.identity.service.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.ZoneId;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = UserController.class)
@ApiTestSupport
class UserControllerTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    TokenIssuer tokens;
    @MockitoBean
    UserService users;

    private final User provisioning =
            User.newUser(PhoneNumber.of("+972501234567"), "Dana Levi", "secret-hash", ZoneId.of("Asia/Jerusalem"));

    private String bearer() {
        return "Bearer " + tokens.issue(provisioning.userId()).token();
    }

    @Test
    void meWithoutATokenIs401() throws Exception {
        mvc.perform(get("/api/v1/users/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_FAILED"));
    }

    @Test
    void meShowsTheProvisioningStatus() throws Exception {
        when(users.me(provisioning.userId())).thenReturn(provisioning);

        mvc.perform(get("/api/v1/users/me").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(provisioning.userId().toString()))
                .andExpect(jsonPath("$.phoneNumber").value("+972501234567"))
                .andExpect(jsonPath("$.fullName").value("Dana Levi"))
                .andExpect(jsonPath("$.timeZone").value("Asia/Jerusalem"))
                .andExpect(jsonPath("$.status").value("PROVISIONING"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
    }

    @Test
    void meShowsActiveAfterTheTransition() throws Exception {
        User active = provisioning.activate(Instant.parse("2026-12-22T10:00:00Z"));
        when(users.me(provisioning.userId())).thenReturn(active);

        mvc.perform(get("/api/v1/users/me").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(UserStatus.ACTIVE.name()));
    }

    @Test
    void meForADeletedUserIs401() throws Exception {
        when(users.me(provisioning.userId())).thenThrow(new UnauthorizedException());

        mvc.perform(get("/api/v1/users/me").header("Authorization", bearer())).andExpect(status().isUnauthorized());
    }

    @Test
    void searchReturnsOnlyThePublicView() throws Exception {
        when(users.searchByPhone("0501234567")).thenReturn(provisioning);

        mvc.perform(get("/api/v1/users/search").param("phone", "0501234567").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(provisioning.userId().toString()))
                .andExpect(jsonPath("$.fullName").value("Dana Levi"))
                .andExpect(jsonPath("$.phoneNumber").value("+972501234567"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist())
                .andExpect(jsonPath("$.timeZone").doesNotExist());
    }

    @Test
    void searchForAnUnknownPhoneIs404NamingThePhone() throws Exception {
        PhoneNumber phone = PhoneNumber.of("+972509999999");
        when(users.searchByPhone("+972509999999")).thenThrow(ResourceNotFoundException.userByPhone(phone));

        mvc.perform(get("/api/v1/users/search").param("phone", "+972509999999").header("Authorization", bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("User with phone number +972509999999 was not found."));
    }

    @Test
    void searchWithoutThePhoneParameterIs400() throws Exception {
        mvc.perform(get("/api/v1/users/search").header("Authorization", bearer()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void searchWithoutATokenIs401() throws Exception {
        mvc.perform(get("/api/v1/users/search").param("phone", "0501234567")).andExpect(status().isUnauthorized());
    }
}
