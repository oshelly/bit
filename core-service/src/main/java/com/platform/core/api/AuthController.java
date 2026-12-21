package com.platform.core.api;

import com.platform.core.api.dto.LoginRequest;
import com.platform.core.api.dto.LoginResponse;
import com.platform.core.api.dto.RegisterRequest;
import com.platform.core.api.dto.RegisterResponse;
import com.platform.core.service.AuthService;
import com.platform.core.service.RegistrationService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final RegistrationService registrationService;
    private final AuthService authService;

    public AuthController(RegistrationService registrationService, AuthService authService) {
        this.registrationService = registrationService;
        this.authService = authService;
    }

    @PostMapping("/register")
    public ResponseEntity<RegisterResponse> register(@Valid @RequestBody RegisterRequest request) {
        RegisterResponse body = RegisterResponse.from(registrationService.register(request.phoneNumber(),
                request.fullName(), request.password(), request.timeZone()));
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(body);
    }

    @PostMapping("/login")
    public ResponseEntity<LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        LoginResponse body = LoginResponse.from(authService.login(request.phoneNumber(), request.password()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
