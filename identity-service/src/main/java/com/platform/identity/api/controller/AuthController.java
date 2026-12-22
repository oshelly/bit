package com.platform.identity.api.controller;

import com.platform.identity.api.dto.LoginRequest;
import com.platform.identity.api.dto.LoginResponse;
import com.platform.identity.api.dto.RegisterRequest;
import com.platform.identity.api.dto.RegisterResponse;
import com.platform.identity.service.AuthService;
import com.platform.identity.service.RegistrationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "Authentication")
@SecurityRequirements
public class AuthController {

    private final RegistrationService registrationService;
    private final AuthService authService;

    public AuthController(RegistrationService registrationService, AuthService authService) {
        this.registrationService = registrationService;
        this.authService = authService;
    }

    @Operation(summary = "Register a user",
            description = """
                    Public. Saves the user with status `PROVISIONING` and appends a `UserRegisteredEvent` to the outbox in one ACID \
                    transaction (the wallet is provisioned asynchronously by the wallet side), and returns an access token so you can \
                    call the other endpoints right away (paste the `token` into **Authorize**).

                    Rules: the phone number must be a valid Israeli or international number and not registered yet \
                    (`05XXXXXXXX` and `+9725XXXXXXXX` are the same number); the password must be 8 to 72 bytes; the name \
                    1 to 120 characters; `timeZone` is optional and must be an IANA id. The password is stored only as a BCrypt hash. \
                    A duplicate (or concurrent duplicate) registration creates exactly one user.""",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Minimal", summary = "Required fields only (use an unregistered number)",
                                    value = """
                                            {
                                              "phoneNumber": "+972501234567",
                                              "fullName": "Dana Levi",
                                              "password": "Sup3r-Secret-pw"
                                            }"""),
                            @ExampleObject(name = "Local phone format and time zone",
                                    summary = "05XXXXXXXX is normalized to +9725XXXXXXXX",
                                    value = """
                                            {
                                              "phoneNumber": "052-123-4567",
                                              "fullName": "Noam Cohen",
                                              "password": "An0ther-Secret-pw",
                                              "timeZone": "Asia/Jerusalem"
                                            }""")})))
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "User saved as `PROVISIONING`. The body contains the token; poll `GET /api/v1/users/me` until `status` is `ACTIVE`."),
            @ApiResponse(responseCode = "400", description = "Invalid input (`INVALID_REQUEST` or `VALIDATION_FAILED`). The `errors` map names each bad field "
                    + "(phone format, blank name, password length, unknown time zone). Values are never echoed."),
            @ApiResponse(responseCode = "409", description = "`PHONE_ALREADY_REGISTERED`: this phone number (in either format) already has an account.")})
    @PostMapping("/register")
    public ResponseEntity<RegisterResponse> register(@Valid @RequestBody RegisterRequest request) {
        RegisterResponse body = RegisterResponse.from(registrationService.register(request.phoneNumber(),
                request.fullName(), request.password(), request.timeZone()));
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(body);
    }

    @Operation(summary = "Log in",
            description = """
                    Public. Exchanges phone number and password for a fresh access token (valid for the configured TTL, default 1 hour). \
                    An unknown phone number and a wrong password produce the identical `401` after the same hashing work, \
                    so the response never reveals whether a number is registered.""",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(name = "Login",
                            summary = "Use the credentials you registered with",
                            value = """
                                    {
                                      "phoneNumber": "+972501234567",
                                      "password": "Sup3r-Secret-pw"
                                    }"""))))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Authenticated. Use `token` in **Authorize**."),
            @ApiResponse(responseCode = "400", description = "Missing or malformed phone number or password."),
            @ApiResponse(responseCode = "401", description = "`AUTHENTICATION_FAILED`: unknown phone number or wrong password (identical response).")})
    @PostMapping("/login")
    public ResponseEntity<LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        LoginResponse body = LoginResponse.from(authService.login(request.phoneNumber(), request.password()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
