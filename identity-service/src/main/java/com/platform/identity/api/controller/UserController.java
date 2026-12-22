package com.platform.identity.api.controller;

import com.platform.identity.api.dto.UserResponse;
import com.platform.identity.api.dto.UserSearchResponse;
import com.platform.identity.api.security.CurrentUser;
import com.platform.identity.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users")
@Tag(name = "Users")
@SecurityRequirement(name = "bearerAuth")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @Operation(summary = "Get my profile",
            description = "Returns the authenticated user's id, phone number, name, time zone and provisioning `status` (`PROVISIONING` or `ACTIVE`). The user is identified by the JWT subject.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The caller's profile."),
            @ApiResponse(responseCode = "401", description = "Missing or invalid token, or the user no longer exists.")})
    @GetMapping("/me")
    public UserResponse me(@AuthenticationPrincipal Jwt jwt) {
        return UserResponse.from(userService.me(CurrentUser.id(jwt)));
    }

    @Operation(summary = "Find a user by phone number",
            description = """
                    Looks up another registered user so you can confirm who you are about to pay or ask. \
                    Returns only the id, name and phone number. The phone may be international or local (`05XXXXXXXX`). \
                    The 404 names the number you searched. This endpoint can reveal whether a number is registered; \
                    rate limiting is planned (see README, Known Limitations).""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The matching user."),
            @ApiResponse(responseCode = "400", description = "The `phone` parameter is missing or not a valid phone number."),
            @ApiResponse(responseCode = "404", description = "`RESOURCE_NOT_FOUND`: no user is registered with this phone number (the detail names it).")})
    @GetMapping("/search")
    public UserSearchResponse search(
            @Parameter(description = "Phone number to look up, international (`+972521234567`) or local (`0521234567`).",
                    example = "+972521234567", required = true)
            @RequestParam("phone") String phone) {
        return UserSearchResponse.from(userService.searchByPhone(phone));
    }
}
