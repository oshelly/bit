package com.platform.core.api.controller;

import com.platform.core.api.dto.WalletResponse;
import com.platform.core.api.security.CurrentUser;
import com.platform.core.service.WalletService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** A wallet is created only by the provisioning saga, and only its owner can read it. */
@RestController
@RequestMapping("/api/v1/wallets")
@Tag(name = "Wallet")
public class WalletController {

    private final WalletService walletService;

    public WalletController(WalletService walletService) {
        this.walletService = walletService;
    }

    @Operation(summary = "Get my wallet and balance",
            description = "Returns the authenticated user's only wallet. Wallets are provisioned asynchronously after registration on identity-service; there is no endpoint to "
                    + "create, list or read anyone else's wallet.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The caller's wallet id, currency and current balance."),
            @ApiResponse(responseCode = "404", description = "`RESOURCE_NOT_FOUND`: the caller has no wallet (not provisioned yet).")})
    @GetMapping("/me")
    public WalletResponse me(@AuthenticationPrincipal Jwt jwt) {
        return WalletResponse.from(walletService.walletOf(CurrentUser.id(jwt)));
    }
}
