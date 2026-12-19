package com.platform.core.api;

import com.platform.core.domain.exception.BusinessRuleException;
import com.platform.core.domain.exception.ConflictException;
import com.platform.core.domain.exception.ErrorCode;
import com.platform.core.domain.exception.ExternalDependencyException;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.observability.LogContext;
import jakarta.persistence.OptimisticLockException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = GlobalExceptionHandlerTest.TestExceptionController.class)
@Import({GlobalExceptionHandler.class, GlobalExceptionHandlerTest.TestExceptionController.class})
class GlobalExceptionHandlerTest {

    @Autowired
    private MockMvc mockMvc;

    @BeforeEach
    void initializeLogContext() {
        LogContext.init("test-tid", "test-sid");
    }

    @AfterEach
    void clearLogContext() {
        LogContext.clear();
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
                .andExpect(jsonPath("$.tid").value("test-tid"));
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
            throw new ResourceNotFoundException();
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

        @GetMapping("/optimistic-lock")
        void optimisticLock() {
            throw new OptimisticLockException();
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
}
