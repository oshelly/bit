package com.platform.core.api.controller;

import com.platform.core.api.dto.CreatePaymentRequestRequest;
import com.platform.core.api.dto.PageResponse;
import com.platform.core.api.dto.PaymentRequestResponse;
import com.platform.core.api.security.CurrentUser;
import com.platform.core.domain.Money;
import com.platform.core.domain.PaymentRequestRole;
import com.platform.core.domain.PaymentRequestStatus;
import com.platform.core.service.PaymentRequestResult;
import com.platform.core.service.PaymentRequestService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** The authenticated user is always the requester (create) or the payer (accept, reject); never taken from the body. */
@RestController
@RequestMapping("/api/v1/payment-requests")
@Tag(name = "Payment Requests")
public class PaymentRequestController {

    private final PaymentRequestService service;

    public PaymentRequestController(PaymentRequestService service) {
        this.service = service;
    }

    @Operation(summary = "Ask another user for money",
            description = """
                    Creates a `PENDING` payment request from the caller (the requester) to the user with `payerPhoneNumber`. \
                    No money moves until the payer accepts it (`POST /payment-requests/{requestId}/accept`).

                    Rules: the payer must be a registered user other than you (`422 SELF_TRANSFER_NOT_ALLOWED` otherwise); \
                    amount greater than 0 with at most 4 decimals; currency `ILS` only; optional note up to 255 characters.

                    Idempotency: `Idempotency-Key` is mandatory and scoped to the requester. The same key with the same payload \
                    returns the stored request with `200` and creates nothing new; the same key with different data is `409`.""",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "With a note", summary = "Ask for 40.00 ILS",
                                    value = """
                                            {
                                              "payerPhoneNumber": "+972521234567",
                                              "amount": 40.00,
                                              "note": "Dinner on Friday"
                                            }"""),
                            @ExampleObject(name = "Minimal, local phone format", summary = "Only the required fields",
                                    value = """
                                            {
                                              "payerPhoneNumber": "0521234567",
                                              "amount": 12.5
                                            }""")})))
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Payment request created with status `PENDING`."),
            @ApiResponse(responseCode = "200", description = "Replay: the same `Idempotency-Key` and payload were already processed; the stored request is returned."),
            @ApiResponse(responseCode = "400", description = "Invalid input: missing or oversized `Idempotency-Key`, bad phone number, amount <= 0 or with more than 4 decimals, "
                    + "unsupported currency, note longer than 255 characters."),
            @ApiResponse(responseCode = "404", description = "`RESOURCE_NOT_FOUND`: you have no wallet yet (provisioning not finished), or no user is registered with the payer phone number (the detail names it)."),
            @ApiResponse(responseCode = "409", description = "`IDEMPOTENCY_KEY_REUSED`: this key was used before with a different payer, amount, currency or note."),
            @ApiResponse(responseCode = "422", description = "`SELF_TRANSFER_NOT_ALLOWED`: you cannot ask yourself for money.")})
    @PostMapping
    public ResponseEntity<PaymentRequestResponse> create(
            @AuthenticationPrincipal Jwt jwt,
            @Parameter(in = ParameterIn.HEADER, name = "Idempotency-Key", required = true,
                    description = "Unique key per intended request, at most 64 characters. Retries reuse the same key.",
                    example = "0c9b8a76-5d4e-4f32-a1b0-9e8d7c6b5a43")
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreatePaymentRequestRequest request) {
        boolean isCurrencyOmitted = request.currency() == null || request.currency().isBlank();
        String currency = isCurrencyOmitted ? Money.ILS : request.currency();
        PaymentRequestResult result = service.create(CurrentUser.id(jwt), request.payerPhoneNumber(),
                Money.of(request.amount(), currency), request.note(), idempotencyKey);
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(PaymentRequestResponse.from(result.request()));
    }

    @Operation(summary = "List my payment requests (paginated)",
            description = """
                    Returns the requests that involve the caller, newest first. `role=INCOMING` lists requests where you are the payer, \
                    `OUTGOING` those you made, `ALL` (default) both. `status` optionally filters by `PENDING`, `ACCEPTED` or `REJECTED`. \
                    Requests of other users are never returned. Paging is offset based (`page` from 0, `size` 1 to 100).""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "A page of the caller's payment requests."),
            @ApiResponse(responseCode = "400", description = "`page` negative, `size` outside 1..100, or `role` / `status` not one of the allowed values.")})
    @GetMapping
    public PageResponse<PaymentRequestResponse> list(
            @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "Zero-based page index.", example = "0", schema = @Schema(minimum = "0", defaultValue = "0"))
            @RequestParam(defaultValue = "0") int page,
            @Parameter(description = "Items per page, 1 to 100.", example = "20", schema = @Schema(minimum = "1", maximum = "100", defaultValue = "20"))
            @RequestParam(defaultValue = "20") int size,
            @Parameter(description = "Which side you are on: INCOMING (you are the payer), OUTGOING (you asked), ALL. Default ALL.",
                    example = "INCOMING", schema = @Schema(allowableValues = {"INCOMING", "OUTGOING", "ALL"}))
            @RequestParam(required = false) PaymentRequestRole role,
            @Parameter(description = "Only requests in this status. Omit for every status.",
                    example = "PENDING", schema = @Schema(allowableValues = {"PENDING", "ACCEPTED", "REJECTED"}))
            @RequestParam(required = false) PaymentRequestStatus status) {
        return PageResponse.from(service.list(CurrentUser.id(jwt), role, status, page, size),
                PaymentRequestResponse::from);
    }

    @Operation(summary = "Accept a payment request (pays the requester)",
            description = """
                    Only the payer can accept. In ONE database transaction the request row is locked, the payer's wallet is debited and the \
                    requester's wallet credited (ordered wallet locks, balanced ledger, outbox event), the transfer is linked as \
                    `transactionId` and the status becomes `ACCEPTED`. If anything fails (for example insufficient funds) nothing \
                    is written and the request stays `PENDING`, so you can retry after topping up.

                    Accepting an already `ACCEPTED` request is a replay: `200` with the stored result and no second transfer, whatever \
                    `Idempotency-Key` is sent. A `REJECTED` request cannot be accepted (`422 INVALID_STATE_TRANSITION`). \
                    `Idempotency-Key` is mandatory (up to 64 characters). There is no request body.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Accepted (or replayed): status `ACCEPTED` with the linked `transactionId`."),
            @ApiResponse(responseCode = "400", description = "Missing or oversized `Idempotency-Key`, or `requestId` is not a valid UUID."),
            @ApiResponse(responseCode = "403", description = "`ACCESS_DENIED`: you are not the payer of this request."),
            @ApiResponse(responseCode = "404", description = "`RESOURCE_NOT_FOUND`: no payment request with this id."),
            @ApiResponse(responseCode = "422", description = "`INVALID_STATE_TRANSITION` (the request was rejected) or `INSUFFICIENT_FUNDS` (your balance is too low; the request stays `PENDING`).")})
    @PostMapping("/{requestId}/accept")
    public PaymentRequestResponse accept(
            @AuthenticationPrincipal Jwt jwt,
            @Parameter(in = ParameterIn.HEADER, name = "Idempotency-Key", required = true,
                    description = "Unique key for this accept attempt, at most 64 characters.",
                    example = "5a4b3c2d-1e0f-4a9b-8c7d-6e5f4a3b2c1d")
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Parameter(description = "Id of the payment request, from the create or list response.",
                    example = "d4e5f6a7-b8c9-4d0e-a1b2-c3d4e5f6a7b8")
            @PathVariable UUID requestId) {
        return PaymentRequestResponse.from(service.accept(CurrentUser.id(jwt), requestId, idempotencyKey).request());
    }

    @Operation(summary = "Reject a payment request",
            description = """
                    Only the payer can reject. A `PENDING` request becomes `REJECTED` and no money moves. Rejecting an already \
                    `REJECTED` request is idempotent (`200`). An `ACCEPTED` request cannot be rejected \
                    (`422 INVALID_STATE_TRANSITION`). No request body and no `Idempotency-Key` are needed.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Rejected (or already rejected): status `REJECTED`."),
            @ApiResponse(responseCode = "400", description = "`requestId` is not a valid UUID."),
            @ApiResponse(responseCode = "403", description = "`ACCESS_DENIED`: you are not the payer of this request."),
            @ApiResponse(responseCode = "404", description = "`RESOURCE_NOT_FOUND`: no payment request with this id."),
            @ApiResponse(responseCode = "422", description = "`INVALID_STATE_TRANSITION`: the request was already accepted.")})
    @PostMapping("/{requestId}/reject")
    public PaymentRequestResponse reject(@AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "Id of the payment request, from the create or list response.",
                    example = "d4e5f6a7-b8c9-4d0e-a1b2-c3d4e5f6a7b8")
            @PathVariable UUID requestId) {
        return PaymentRequestResponse.from(service.reject(CurrentUser.id(jwt), requestId).request());
    }
}
