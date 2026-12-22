package com.platform.history.api.advice;

import com.platform.history.domain.exception.BusinessRuleException;
import com.platform.history.domain.exception.ConflictException;
import com.platform.history.domain.exception.ErrorCode;
import com.platform.history.domain.exception.InvalidRequestException;
import com.platform.observability.LogContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = ErrorCodeMappingTest.CodeController.class)
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc(addFilters = false)
@Import({GlobalExceptionHandler.class, ErrorCodeMappingTest.CodeController.class})
class ErrorCodeMappingTest {

    @Autowired
    private MockMvc mockMvc;

    @BeforeEach
    void init() {
        LogContext.init("code-tid", "code-sid");
    }

    @AfterEach
    void clear() {
        LogContext.clear();
    }

    @Test
    void insufficientFundsMapsToUnprocessableEntity() throws Exception {
        assertProblem("/codes/insufficient-funds", 422, "INSUFFICIENT_FUNDS", "Insufficient funds");
    }

    @Test
    void selfTransferNotAllowedMapsToUnprocessableEntity() throws Exception {
        assertProblem("/codes/self-transfer", 422, "SELF_TRANSFER_NOT_ALLOWED", "You cannot transfer money to yourself");
    }

    @Test
    void invalidStateTransitionMapsToUnprocessableEntity() throws Exception {
        assertProblem("/codes/invalid-state", 422, "INVALID_STATE_TRANSITION", "The request is not in a state that allows this operation");
    }

    @Test
    void currencyMismatchMapsToUnprocessableEntityWithBothCurrencies() throws Exception {
        assertProblem("/codes/currency-mismatch", 422, "CURRENCY_MISMATCH",
                "Cannot transfer between different currencies: source is 'ILS' and target is 'USD'");
    }

    @Test
    void idempotencyKeyRequiredMapsToBadRequest() throws Exception {
        assertProblem("/codes/key-required", 400, "IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key header is required");
    }

    @Test
    void idempotencyKeyReusedMapsToConflict() throws Exception {
        assertProblem("/codes/key-reused", 409, "IDEMPOTENCY_KEY_REUSED", "Idempotency-Key was already used");
    }

    @Test
    void unauthorizedMapsTo401WithASafeMessage() throws Exception {
        assertProblem("/codes/unauthorized", 401, "AUTHENTICATION_FAILED", "Authentication failed");
    }

    @Test
    void forbiddenMapsTo403() throws Exception {
        assertProblem("/codes/forbidden", 403, "ACCESS_DENIED", "Access to this resource is denied");
    }

    @Test
    void phoneAlreadyRegisteredMapsToConflict() throws Exception {
        assertProblem("/codes/phone-taken", 409, "PHONE_ALREADY_REGISTERED", "This phone number is already registered");
    }

    @Test
    void invalidRequestFamilyMapsToBadRequest() throws Exception {
        assertProblem("/codes/invalid", 400, "INVALID_REQUEST", "Request contains invalid values");
    }

    private void assertProblem(String path, int status, String errorCode, String detailPrefix) throws Exception {
        mockMvc.perform(get(path))
                .andExpect(status().is(status))
                .andExpect(jsonPath("$.status").value(status))
                .andExpect(jsonPath("$.errorCode").value(errorCode))
                .andExpect(jsonPath("$.tid").value("code-tid"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.startsWith(detailPrefix)));
    }

    @RestController
    @RequestMapping("/codes")
    static class CodeController {

        @GetMapping("/insufficient-funds")
        void insufficientFunds() {
            throw new BusinessRuleException(ErrorCode.INSUFFICIENT_FUNDS);
        }

        @GetMapping("/invalid-state")
        void invalidState() {
            throw new BusinessRuleException(ErrorCode.INVALID_STATE_TRANSITION);
        }

        @GetMapping("/self-transfer")
        void selfTransfer() {
            throw new BusinessRuleException(ErrorCode.SELF_TRANSFER_NOT_ALLOWED);
        }

        @GetMapping("/currency-mismatch")
        void currencyMismatch() {
            throw new BusinessRuleException(ErrorCode.CURRENCY_MISMATCH,
                    "Cannot transfer between different currencies: source is 'ILS' and target is 'USD'");
        }

        @GetMapping("/key-required")
        void keyRequired() {
            throw new InvalidRequestException(ErrorCode.IDEMPOTENCY_KEY_REQUIRED);
        }

        @GetMapping("/key-reused")
        void keyReused() {
            throw new ConflictException(ErrorCode.IDEMPOTENCY_KEY_REUSED);
        }

        @GetMapping("/unauthorized")
        void unauthorized() {
            throw new com.platform.history.domain.exception.UnauthorizedException();
        }

        @GetMapping("/forbidden")
        void forbidden() {
            throw new com.platform.history.domain.exception.ForbiddenException();
        }

        @GetMapping("/phone-taken")
        void phoneTaken() {
            throw new ConflictException(ErrorCode.PHONE_ALREADY_REGISTERED);
        }

        @GetMapping("/invalid")
        void invalid() {
            throw new InvalidRequestException(ErrorCode.INVALID_REQUEST);
        }
    }
}
