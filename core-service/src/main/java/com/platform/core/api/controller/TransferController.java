package com.platform.core.api.controller;

import com.platform.core.api.dto.TransferRequest;
import com.platform.core.api.dto.TransferResponse;
import com.platform.core.api.security.CurrentUser;
import com.platform.core.domain.Money;
import com.platform.core.service.TransferResult;
import com.platform.core.service.TransferService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/transfers")
@Tag(name = "Transfers")
public class TransferController {

    private final TransferService transferService;

    public TransferController(TransferService transferService) {
        this.transferService = transferService;
    }

    /** The sender is the JWT subject; the recipient is addressed by phone number. */
    @Operation(summary = "Send money to another user by phone number",
            description = """
                    Moves `amount` from the caller's wallet to the wallet of the user with `recipientPhoneNumber`, atomically: \
                    both wallets are locked in a fixed order, a balanced double-entry ledger is written and an outbox event is \
                    recorded in one database transaction. The response is `PENDING`: funds have moved already, only the \
                    asynchronous settlement confirmation is pending.

                    Rules: the sender is always the authenticated user (it cannot be chosen); you cannot send to yourself; \
                    the balance may not go negative; currency is `ILS` only.

                    Idempotency: `Idempotency-Key` is mandatory. Repeating the same key with the same recipient, amount and \
                    currency returns the stored transfer with `200` and moves nothing again; the same key with different \
                    data is `409`. Use a new unique key (for example a UUID) for each new transfer.""",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "International phone", summary = "Send 25.50 ILS",
                                    value = """
                                            {
                                              "recipientPhoneNumber": "+972521234567",
                                              "amount": 25.50
                                            }"""),
                            @ExampleObject(name = "Local phone with explicit currency",
                                    summary = "05XXXXXXXX is accepted; currency is optional",
                                    value = """
                                            {
                                              "recipientPhoneNumber": "0521234567",
                                              "amount": 10,
                                              "currency": "ILS"
                                            }""")})))
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Transfer created (status `PENDING`)."),
            @ApiResponse(responseCode = "200", description = "Replay: the same `Idempotency-Key` and payload were already processed; the stored transfer is returned and no money moved."),
            @ApiResponse(responseCode = "400", description = "Invalid input: missing `Idempotency-Key` (`IDEMPOTENCY_KEY_REQUIRED`), key longer than 64 characters, "
                    + "bad phone number, amount <= 0 or with more than 4 decimals, unsupported currency. The `errors` map names the field."),
            @ApiResponse(responseCode = "404", description = "`RESOURCE_NOT_FOUND`: you have no wallet yet (provisioning not finished), or no user is registered with the recipient phone number (the detail names it)."),
            @ApiResponse(responseCode = "409", description = "`IDEMPOTENCY_KEY_REUSED`: this key was used before with a different recipient, amount or currency."),
            @ApiResponse(responseCode = "422", description = "Business rule violated: `INSUFFICIENT_FUNDS` (balance too low) or `SELF_TRANSFER_NOT_ALLOWED` (recipient is you).")})
    @PostMapping
    public ResponseEntity<TransferResponse> transfer(
            @AuthenticationPrincipal Jwt jwt,
            @Parameter(in = ParameterIn.HEADER, name = "Idempotency-Key", required = true,
                    description = "Unique key per intended transfer, at most 64 characters. Retries of the same transfer reuse the same key.",
                    example = "7d1f6a52-3b4c-4e8d-9a10-5c2b7e9f0a14")
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody TransferRequest request) {
        boolean isCurrencyOmitted = request.currency() == null || request.currency().isBlank();
        String currency = isCurrencyOmitted ? Money.ILS : request.currency();
        TransferResult result = transferService.transfer(CurrentUser.id(jwt), request.recipientPhoneNumber(),
                Money.of(request.amount(), currency), idempotencyKey);
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(TransferResponse.from(result.transaction()));
    }
}
