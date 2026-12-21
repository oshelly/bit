package com.platform.core.api;

import com.platform.core.api.dto.WalletResponse;
import com.platform.core.service.WalletService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** A wallet is created only by registration, and only its owner can read it. */
@RestController
@RequestMapping("/api/v1/wallets")
public class WalletController {

    private final WalletService walletService;

    public WalletController(WalletService walletService) {
        this.walletService = walletService;
    }

    @GetMapping("/me")
    public WalletResponse me(@AuthenticationPrincipal Jwt jwt) {
        return WalletResponse.from(walletService.walletOf(CurrentUser.id(jwt)));
    }
}
