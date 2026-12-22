package com.platform.identity.api.controller;

import com.platform.identity.domain.IssuedToken;
import com.platform.identity.domain.PhoneNumber;
import com.platform.identity.domain.User;
import com.platform.identity.domain.exception.ConflictException;
import com.platform.identity.domain.exception.ErrorCode;
import com.platform.identity.domain.exception.UnauthorizedException;
import com.platform.identity.service.AuthService;
import com.platform.identity.service.LoginResult;
import com.platform.identity.service.RegistrationResult;
import com.platform.identity.service.RegistrationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.ZoneId;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = AuthController.class)
@ApiTestSupport
class AuthControllerTest {

    private static final Instant EXPIRES = Instant.parse("2030-01-01T00:00:00Z");

    @Autowired
    MockMvc mvc;
    @MockitoBean
    RegistrationService registration;
    @MockitoBean
    AuthService auth;

    private User user() {
        return User.newUser(PhoneNumber.of("+972501234567"), "Dana Levi", "secret-hash", ZoneId.of("Asia/Jerusalem"));
    }

    @Test
    void registerReturns201WithAProvisioningUserAndTokenButNoWalletOrSecrets() throws Exception {
        User user = user();
        when(registration.register(eq("+972501234567"), eq("Dana Levi"), eq("Sup3r-Secret-pw"), any()))
                .thenReturn(new RegistrationResult(user, new IssuedToken("jwt-token", EXPIRES)));

        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content("""
                        {"phoneNumber":"+972501234567","fullName":"Dana Levi","password":"Sup3r-Secret-pw"}"""))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.userId").value(user.userId().toString()))
                .andExpect(jsonPath("$.phoneNumber").value("+972501234567"))
                .andExpect(jsonPath("$.fullName").value("Dana Levi"))
                .andExpect(jsonPath("$.timeZone").value("Asia/Jerusalem"))
                .andExpect(jsonPath("$.status").value("PROVISIONING"))
                .andExpect(jsonPath("$.token").value("jwt-token"))
                .andExpect(jsonPath("$.expiresAt").value("2030-01-01T00:00:00Z"))
                .andExpect(jsonPath("$.walletId").doesNotExist())
                .andExpect(jsonPath("$.balance").doesNotExist())
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
    }

    @Test
    void registerWithBlankFieldsIs400WithAFieldMap() throws Exception {
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phoneNumber\":\"\",\"fullName\":\"\",\"password\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors.phoneNumber").exists());
    }

    @Test
    void registerWithADuplicatePhoneIs409() throws Exception {
        when(registration.register(any(), any(), any(), any()))
                .thenThrow(new ConflictException(ErrorCode.PHONE_ALREADY_REGISTERED));

        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content("""
                        {"phoneNumber":"+972501234567","fullName":"Dana Levi","password":"Sup3r-Secret-pw"}"""))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("PHONE_ALREADY_REGISTERED"));
    }

    @Test
    void loginReturnsATokenForAProvisioningUser() throws Exception {
        when(auth.login("+972501234567", "Sup3r-Secret-pw"))
                .thenReturn(new LoginResult(user(), new IssuedToken("jwt-token", EXPIRES)));

        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phoneNumber\":\"+972501234567\",\"password\":\"Sup3r-Secret-pw\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.token").value("jwt-token"))
                .andExpect(jsonPath("$.expiresAt").value("2030-01-01T00:00:00Z"));
    }

    @Test
    void badCredentialsAre401WithTheFixedMessage() throws Exception {
        when(auth.login(any(), any())).thenThrow(new UnauthorizedException());

        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phoneNumber\":\"+972501234567\",\"password\":\"wrong-password\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_FAILED"));
    }
}
