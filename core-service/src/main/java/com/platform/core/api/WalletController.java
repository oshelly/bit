package com.platform.core.api;

import com.platform.core.api.dto.CreateWalletRequest;
import com.platform.core.api.dto.WalletResponse;
import com.platform.core.service.WalletCreation;
import com.platform.core.service.WalletService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/wallets")
public class WalletController {

    private final WalletService walletService;

    public WalletController(WalletService walletService) {
        this.walletService = walletService;
    }

    @PostMapping
    public ResponseEntity<WalletResponse> create(@Valid @RequestBody CreateWalletRequest request) {
        WalletCreation creation = walletService.createWallet(request.customerId(), request.currency(),
                request.timeZone());
        return ResponseEntity.status(creation.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(WalletResponse.from(creation.wallet()));
    }

    @GetMapping("/{walletId}")
    public WalletResponse get(@PathVariable UUID walletId) {
        return WalletResponse.from(walletService.getWallet(walletId));
    }
}
