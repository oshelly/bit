package com.platform.identity.api.advice;

import com.platform.identity.domain.exception.BusinessRuleException;
import com.platform.identity.domain.exception.ConflictException;
import com.platform.identity.domain.exception.ErrorCode;
import com.platform.identity.domain.exception.ExternalDependencyException;
import com.platform.identity.domain.exception.InvalidRequestException;
import com.platform.identity.domain.exception.ResourceNotFoundException;
import com.platform.observability.LogContext;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.OptimisticLockingFailureException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = GlobalExceptionHandlerTest.TestExceptionController.class)
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc(addFilters = false)
@Import({GlobalExceptionHandler.class, GlobalExceptionHandlerTest.TestExceptionController.class})
class GlobalExceptionHandlerTest {

    @Autowired
    private MockMvc mockMvc;

    private final Logger handlerLogger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
    private ListAppender<ILoggingEvent> logEvents;

    private static final java.util.UUID MISSING_ID = java.util.UUID.fromString("11111111-2222-3333-4444-555555555555");

    @BeforeEach
    void initializeLogContext() {
        LogContext.init("test-tid", "test-sid");
        logEvents = new ListAppender<>();
        logEvents.start();
        handlerLogger.addAppender(logEvents);
    }

    @AfterEach
    void clearLogContext() {
        handlerLogger.detachAppender(logEvents);
        LogContext.clear();
    }

    private List<ILoggingEvent> warnings() {
        return logEvents.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
    }

    @Test
    void mapsIllegalArgumentToBadRequestProblemWithTid() throws Exception {
        mockMvc.perform(get("/test/errors/illegal-argument").header("X-TID", "test-tid"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.tid").value("test-tid"));
    }

    @Test
    void mapsValidationFailureToBadRequestProblemWithTid() throws Exception {
        mockMvc.perform(post("/test/errors/validation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.tid").value("test-tid"))
                .andExpect(jsonPath("$.detail").value("value: must not be blank"))
                .andExpect(jsonPath("$.errors.value").value("must not be blank"));
    }

    @Test
    void validationDetailNamesEveryFailingFieldAndErrorsIsAFieldMap() throws Exception {
        mockMvc.perform(post("/test/errors/validation-multi")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.detail").value("name: must not be blank; quantity: must not be null"))
                .andExpect(jsonPath("$.errors.name").value("must not be blank"))
                .andExpect(jsonPath("$.errors.quantity").value("must not be null"));
    }

    @Test
    void domainFieldErrorNamesTheFieldTheValueAndWhatWasExpected() throws Exception {
        mockMvc.perform(get("/test/errors/unsupported-currency"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.tid").value("test-tid"))
                .andExpect(jsonPath("$.detail").value("currency: unsupported value 'NIS' (expected ILS)"))
                .andExpect(jsonPath("$.errors.currency").value("unsupported value 'NIS' (expected ILS)"));
    }

    @Test
    void echoedClientValuesAreSanitizedAndTruncated() throws Exception {
        mockMvc.perform(get("/test/errors/hostile-value"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(
                        org.hamcrest.Matchers.not(org.hamcrest.Matchers.anyOf(
                                org.hamcrest.Matchers.containsString("<"),
                                org.hamcrest.Matchers.containsString("\n"),
                                org.hamcrest.Matchers.containsString("secret-tail")))))
                .andExpect(jsonPath("$.detail").value(
                        "currency: unsupported value '?script?alert?1???sc' (expected ILS)"));
    }

    @Test
    void missingIdempotencyKeyDomainErrorNamesTheHeader() throws Exception {
        mockMvc.perform(get("/test/errors/missing-idempotency-key"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_REQUIRED"))
                .andExpect(jsonPath("$.detail").value("Missing required header: Idempotency-Key"))
                .andExpect(jsonPath("$.errors['Idempotency-Key']").value("required header is missing"));
    }

    @Test
    void missingRequiredHeaderIsNamed() throws Exception {
        mockMvc.perform(get("/test/errors/required-header"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.detail").value("Missing required header: X-Required"))
                .andExpect(jsonPath("$.errors['X-Required']").value("required header is missing"));
    }

    @Test
    void missingIdempotencyKeyHeaderMapsToItsOwnErrorCode() throws Exception {
        mockMvc.perform(get("/test/errors/required-idempotency-header"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_REQUIRED"))
                .andExpect(jsonPath("$.detail").value("Missing required header: Idempotency-Key"));
    }

    @Test
    void missingRequestParameterIsNamed() throws Exception {
        mockMvc.perform(get("/test/errors/required-param"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Missing required parameter: q"))
                .andExpect(jsonPath("$.errors.q").value("required parameter is missing"));
    }

    @Test
    void malformedPathVariableNamesTheParameterAndExpectedType() throws Exception {
        mockMvc.perform(get("/test/errors/path/not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.detail").value("id: invalid value, expected UUID"))
                .andExpect(jsonPath("$.errors.id").value("invalid value, expected UUID"));
    }

    @Test
    void malformedJsonBodyIsABadRequestWithoutParserInternals() throws Exception {
        mockMvc.perform(post("/test/errors/body")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\": "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.detail").value("Malformed request body: invalid JSON"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("jackson"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("com.fasterxml"))));
    }

    @Test
    void invalidFieldTypeInTheBodyNamesTheFieldButNotTheRawValue() throws Exception {
        mockMvc.perform(post("/test/errors/body")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":\"private-value-123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("id: invalid value, expected UUID"))
                .andExpect(jsonPath("$.errors.id").value("invalid value, expected UUID"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private-value-123"))));
    }

    @Test
    void illegalArgumentNeverLeaksItsMessage() throws Exception {
        mockMvc.perform(get("/test/errors/illegal-argument-sensitive"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(ErrorCode.INVALID_REQUEST.safeMessage()))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("jdbc"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("NullPointerException"))));
    }

    @Test
    void everyBadRequestIsLoggedAtWarnWithCodeAndDetailAndTid() throws Exception {
        mockMvc.perform(get("/test/errors/unsupported-currency")).andExpect(status().isBadRequest());

        assertThat(warnings()).hasSize(1);
        ILoggingEvent event = warnings().get(0);
        assertThat(event.getFormattedMessage())
                .isEqualTo("API error [INVALID_REQUEST]: currency: unsupported value 'NIS' (expected ILS)");
        assertThat(event.getMDCPropertyMap()).containsEntry("TID", "test-tid");
        assertThat(event.getThrowableProxy()).isNull();
    }

    @Test
    void validationAndFrameworkBadRequestsAreAlsoLoggedAtWarn() throws Exception {
        mockMvc.perform(post("/test/errors/validation").contentType(MediaType.APPLICATION_JSON).content("{\"value\":\"\"}"));
        mockMvc.perform(get("/test/errors/path/not-a-uuid"));
        mockMvc.perform(get("/test/errors/required-header"));
        mockMvc.perform(get("/test/errors/illegal-argument"));

        assertThat(warnings()).extracting(ILoggingEvent::getFormattedMessage).containsExactly(
                "API error [VALIDATION_FAILED]: value: must not be blank",
                "API error [INVALID_REQUEST]: id: invalid value, expected UUID",
                "API error [INVALID_REQUEST]: Missing required header: X-Required",
                "API error [INVALID_REQUEST]: " + ErrorCode.INVALID_REQUEST.safeMessage());
    }


    @Test
    void every4xxIsLoggedAtWarnWithCodeAndDetail() throws Exception {
        mockMvc.perform(get("/test/errors/business-rule")).andExpect(status().isUnprocessableEntity());
        mockMvc.perform(get("/test/errors/not-found")).andExpect(status().isNotFound());
        mockMvc.perform(get("/test/errors/platform-conflict")).andExpect(status().isConflict());
        mockMvc.perform(get("/test/errors/optimistic-lock")).andExpect(status().isConflict());

        assertThat(warnings()).extracting(ILoggingEvent::getFormattedMessage).containsExactly(
                "API error [BUSINESS_RULE_VIOLATION]: " + ErrorCode.BUSINESS_RULE_VIOLATION.safeMessage(),
                "API error [RESOURCE_NOT_FOUND]: User " + MISSING_ID + " was not found.",
                "API error [CONFLICT]: " + ErrorCode.CONFLICT.safeMessage(),
                "API error [CONFLICT]: " + ErrorCode.CONFLICT.safeMessage());
        assertThat(warnings()).allSatisfy(e -> assertThat(e.getMDCPropertyMap()).containsEntry("TID", "test-tid"));
    }

    @Test
    void notFoundNamesTheMissingResourceInTheDetail() throws Exception {
        mockMvc.perform(get("/test/errors/not-found"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("RESOURCE_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value("User " + MISSING_ID + " was not found."))
                .andExpect(jsonPath("$.tid").value("test-tid"));
    }

    @Test
    void unexpectedServerErrorsAreNotLoggedAsWarnings() throws Exception {
        mockMvc.perform(get("/test/errors/unexpected")).andExpect(status().isInternalServerError());

        assertThat(warnings()).isEmpty();
    }

    @Test
    void mapsOptimisticLockAndIntegrityFailuresToConflictProblems() throws Exception {
        mockMvc.perform(get("/test/errors/optimistic-lock"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.errorCode").value("CONFLICT"));
        mockMvc.perform(get("/test/errors/data-integrity"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.errorCode").value("CONFLICT"));
    }

    @Test
    void mapsPlatformExceptionFamiliesToSafeProblemsWithErrorCodesAndTid() throws Exception {
        mockMvc.perform(get("/test/errors/business-rule"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.status").value(422))
                .andExpect(jsonPath("$.errorCode").value("BUSINESS_RULE_VIOLATION"))
                .andExpect(jsonPath("$.detail").value(ErrorCode.BUSINESS_RULE_VIOLATION.safeMessage()))
                .andExpect(jsonPath("$.tid").value("test-tid"));

        mockMvc.perform(get("/test/errors/not-found"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.errorCode").value("RESOURCE_NOT_FOUND"));

        mockMvc.perform(get("/test/errors/platform-conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.errorCode").value("CONFLICT"));

        mockMvc.perform(get("/test/errors/external-failure"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.status").value(502))
                .andExpect(jsonPath("$.errorCode").value("EXTERNAL_DEPENDENCY_FAILURE"))
                .andExpect(jsonPath("$.detail").value(
                        ErrorCode.EXTERNAL_DEPENDENCY_FAILURE.safeMessage()
                ));

        mockMvc.perform(get("/test/errors/external-unavailable"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.errorCode").value("EXTERNAL_DEPENDENCY_UNAVAILABLE"));
    }

    @Test
    void mapsUnexpectedFailuresToSanitizedInternalServerErrorProblem() throws Exception {
        mockMvc.perform(get("/test/errors/unexpected"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.errorCode").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.detail").value("An unexpected error occurred."));
    }

    @RestController
    @RequestMapping("/test/errors")
    public static class TestExceptionController {

        @GetMapping("/illegal-argument")
        void illegalArgument() {
            throw new IllegalArgumentException("Invalid input");
        }

        @GetMapping("/business-rule")
        void businessRule() {
            throw new BusinessRuleException();
        }

        @GetMapping("/not-found")
        void notFound() {
            throw ResourceNotFoundException.user(MISSING_ID);
        }

        @GetMapping("/platform-conflict")
        void platformConflict() {
            throw new ConflictException();
        }

        @GetMapping("/external-failure")
        void externalFailure() {
            throw new ExternalDependencyException(
                    new IllegalStateException("Sensitive dependency failure details")
            );
        }

        @GetMapping("/external-unavailable")
        void externalUnavailable() {
            throw ExternalDependencyException.unavailable();
        }

        @PostMapping("/validation")
        void validation(@Valid @RequestBody TestRequest request) {
        }

        @PostMapping("/validation-multi")
        void validationMulti(@Valid @RequestBody MultiRequest request) {
        }

        @GetMapping("/unsupported-currency")
        void unsupportedCurrency() {
            throw InvalidRequestException.unsupportedValue("currency", "NIS", "ILS");
        }

        @GetMapping("/hostile-value")
        void hostileValue() {
            throw InvalidRequestException.unsupportedValue("currency", "<script>alert(1)</script>\nsecret-tail", "ILS");
        }

        @GetMapping("/missing-idempotency-key")
        void missingIdempotencyKey() {
            throw InvalidRequestException.missingHeader("Idempotency-Key");
        }

        @GetMapping("/required-header")
        void requiredHeader(@RequestHeader("X-Required") String value) {
        }

        @GetMapping("/required-idempotency-header")
        void requiredIdempotencyHeader(@RequestHeader("Idempotency-Key") String value) {
        }

        @GetMapping("/required-param")
        void requiredParam(@RequestParam("q") String q) {
        }

        @GetMapping("/path/{id}")
        void path(@PathVariable UUID id) {
        }

        @PostMapping("/body")
        void body(@RequestBody UuidBody body) {
        }

        @GetMapping("/illegal-argument-sensitive")
        void illegalArgumentSensitive() {
            throw new IllegalArgumentException("jdbc:postgresql://secret-host java.lang.NullPointerException");
        }

        @GetMapping("/optimistic-lock")
        void optimisticLock() {
            throw new OptimisticLockingFailureException("stale");
        }

        @GetMapping("/data-integrity")
        void dataIntegrity() {
            throw new DataIntegrityViolationException("conflicting database state");
        }

        @GetMapping("/unexpected")
        void unexpected() {
            throw new IllegalStateException("sensitive internal details");
        }
    }

    public record TestRequest(@NotBlank String value) {
    }

    public record MultiRequest(@NotBlank String name, @NotNull Integer quantity) {
    }

    public record UuidBody(UUID id) {
    }
}
