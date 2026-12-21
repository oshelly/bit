package com.platform.core.api;

import com.platform.core.api.dto.UserResponse;
import com.platform.core.api.dto.UserSearchResponse;
import com.platform.core.service.UserService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping("/me")
    public UserResponse me(@AuthenticationPrincipal Jwt jwt) {
        return UserResponse.from(userService.me(CurrentUser.id(jwt)));
    }

    @GetMapping("/search")
    public UserSearchResponse search(@RequestParam("phone") String phone) {
        return UserSearchResponse.from(userService.searchByPhone(phone));
    }
}
