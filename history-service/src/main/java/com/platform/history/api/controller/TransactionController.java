package com.platform.history.api.controller;

import com.platform.history.api.dto.PageResponse;
import com.platform.history.api.dto.TransactionHistoryItemResponse;
import com.platform.history.api.security.CurrentUser;
import com.platform.history.domain.TransactionStatus;
import com.platform.history.domain.TransactionType;
import com.platform.history.service.HistoryQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/transactions")
@Tag(name = "Transactions")
@SecurityRequirement(name = "bearerAuth")
public class TransactionController {

    private final HistoryQueryService queryService;

    public TransactionController(HistoryQueryService queryService) {
        this.queryService = queryService;
    }

    /** The caller's wallet history, newest first. */
    @Operation(summary = "List my transaction history (paginated)",
            description = """
                    Pages through the caller's transaction history, newest first \
                    (`occurredAt` descending, ties broken by transaction id so pages are stable). The user always comes from \
                    the JWT; there is no way to read another user's history.

                    Each item has a `direction`: `OUTGOING` (you sent), `INCOMING` (you received from a user) or `SYSTEM_CREDIT` \
                    (platform credit such as the welcome balance, with `counterparty` null), plus the counterparty's phone number and name.

                    Optional filters (combinable, all applied together): `from` / `to` (inclusive ISO-8601 instants on `occurredAt`; `from` after `to` is a `400`), \
                    `type` (DEPOSIT, TRANSFER, REVERSAL) and `status` (PENDING, COMPLETED, FAILED). Totals and pages describe the filtered result.

                    Served from the CQRS read model: a new transaction shows up once the projector has applied its event \
                    (eventually consistent, usually well under a second). Paging is offset based (`page` from 0, `size` 1 to 100). Cursor pagination is planned.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "A page of history items. `totalElements` and `totalPages` describe the whole history."),
            @ApiResponse(responseCode = "400", description = "`page` is negative or `size` is outside 1..100, `from` is after `to` (the `errors` map names the parameter), or a parameter is malformed (not a number, not an ISO-8601 instant, unknown `type` or `status`).")
    })
    @GetMapping
    public PageResponse<TransactionHistoryItemResponse> list(@AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "Zero-based page index.", example = "0", schema = @Schema(minimum = "0", defaultValue = "0"))
            @RequestParam(defaultValue = "0") int page,
            @Parameter(description = "Items per page, 1 to 100.", example = "20", schema = @Schema(minimum = "1", maximum = "100", defaultValue = "20"))
            @RequestParam(defaultValue = "20") int size,
            @Parameter(description = "Only transactions created at or after this instant (inclusive), ISO-8601, for example `2026-12-01T00:00:00Z`. Must not be after `to`.",
                    example = "2026-12-01T00:00:00Z")
            @RequestParam(required = false) Instant from,
            @Parameter(description = "Only transactions created at or before this instant (inclusive), ISO-8601, for example `2026-12-31T23:59:59Z`.",
                    example = "2026-12-31T23:59:59Z")
            @RequestParam(required = false) Instant to,
            @Parameter(description = "Only this kind of transaction. Omit for every kind.", example = "TRANSFER",
                    schema = @Schema(allowableValues = {"DEPOSIT", "TRANSFER", "REVERSAL"}))
            @RequestParam(required = false) TransactionType type,
            @Parameter(description = "Only transactions in this settlement status. Omit for every status.", example = "COMPLETED",
                    schema = @Schema(allowableValues = {"PENDING", "COMPLETED", "FAILED"}))
            @RequestParam(required = false) TransactionStatus status) {
        return PageResponse.from(queryService.list(CurrentUser.id(jwt), from, to, type, status, page, size),
                TransactionHistoryItemResponse::from);
    }

    @Operation(summary = "Get one transaction",
            description = "Returns a transaction by id, including its settlement `status` (PENDING, then COMPLETED or FAILED) and, for a reversal, "
                    + "the transaction it compensates. Visible only to the owners of its source or target wallet; for everyone else the "
                    + "answer is the same `404` as for an id that does not exist, so existence is not revealed.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The transaction."),
            @ApiResponse(responseCode = "400", description = "`transactionId` is not a valid UUID."),
            @ApiResponse(responseCode = "404", description = "`RESOURCE_NOT_FOUND`: no such transaction, or you are not a party to it.")})
    @GetMapping("/{transactionId}")
    public TransactionHistoryItemResponse get(@AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "Transaction id, for example from a transfer response.",
                    example = "b1c2d3e4-f5a6-4b7c-8d9e-0f1a2b3c4d5e")
            @PathVariable UUID transactionId) {
        return TransactionHistoryItemResponse.from(queryService.get(CurrentUser.id(jwt), transactionId));
    }
}
