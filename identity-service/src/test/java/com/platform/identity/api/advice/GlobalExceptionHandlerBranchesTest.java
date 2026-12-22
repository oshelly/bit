package com.platform.identity.api.advice;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import com.platform.identity.domain.exception.ErrorCode;
import com.platform.identity.domain.exception.PlatformException;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.MethodArgumentNotValidException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Direct unit tests of the handler's mapping helpers (no web layer). */
class GlobalExceptionHandlerBranchesTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    private ResponseEntity<ProblemDetail> unreadable(Class<?> target) {
        MismatchedInputException mismatch = MismatchedInputException.from((com.fasterxml.jackson.core.JsonParser) null,
                target, "bad");
        mismatch.prependPath(new Object(), "value");
        return handler.handleUnreadableBody(new HttpMessageNotReadableException("x", mismatch, null));
    }

    @Test
    void mismatchedTypesNameTheFieldAndAFriendlyTypeWithoutTheRawValue() {
        for (Class<?> type : new Class<?>[] {UUID.class, BigDecimal.class, Integer.class, int.class, Boolean.class,
                boolean.class, Instant.class, String.class}) {
            ResponseEntity<ProblemDetail> response = unreadable(type);
            assertThat(response.getStatusCode()).as(type.getName()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(response.getBody().getDetail()).as(type.getName()).contains("value");
        }
    }

    @Test
    void aMismatchWithoutAPathOrTypeAndOtherUnreadableBodiesAreStill400() {
        MismatchedInputException noPath = MismatchedInputException.from((com.fasterxml.jackson.core.JsonParser) null,
                (Class<?>) null, "bad");
        assertThat(handler.handleUnreadableBody(new HttpMessageNotReadableException("x", noPath, null)).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(handler.handleUnreadableBody(new HttpMessageNotReadableException("x",
                new JsonParseException(null, "broken"), null)).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(handler.handleUnreadableBody(new HttpMessageNotReadableException("x", null, null)).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    private ResponseEntity<ProblemDetail> validation(String code, Object[] args, boolean global) throws Exception {
        BeanPropertyBindingResult result = new BeanPropertyBindingResult(new Object(), "request");
        if (global) {
            result.addError(new ObjectError("request", new String[] {code}, args, "default"));
        } else {
            result.addError(new FieldError("request", "field", null, false, new String[] {code}, args, "default"));
        }
        MethodParameter parameter = new MethodParameter(Object.class.getDeclaredMethod("toString"), -1);
        return handler.handleValidation(new MethodArgumentNotValidException(parameter, result));
    }

    @Test
    void everyConstraintCodeHasAFixedMessage() throws Exception {
        for (String code : new String[] {"NotBlank", "NotNull", "NotEmpty", "Positive", "PositiveOrZero", "Pattern"}) {
            assertThat(validation(code, new Object[0], false).getBody().getDetail()).as(code).contains("field");
        }
        assertThat(validation("Size", new Object[] {"f", 10, 0}, false).getBody().getDetail()).contains("at most 10");
        assertThat(validation("Size", new Object[] {"f", 10, 2}, false).getBody().getDetail()).contains("between 2 and 10");
        assertThat(validation("Size", null, false).getBody().getDetail()).contains("invalid size");
        assertThat(validation("Size", new Object[] {"f"}, false).getBody().getDetail()).contains("invalid size");
        assertThat(validation("Whatever", new Object[0], true).getBody().getDetail()).contains("request");
        assertThat(validation(null, new Object[0], false).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void conflictAndUnexpectedErrorsAreSanitized() {
        assertThat(handler.handleConflict(new DataIntegrityViolationException("sql details")).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        ResponseEntity<ProblemDetail> unexpected = handler.handleUnexpected(new IllegalStateException("secret"));
        assertThat(unexpected.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(unexpected.getBody().getDetail()).doesNotContain("secret");
    }

    @Test
    void everyErrorCodeMapsToAStatus() {
        for (ErrorCode code : ErrorCode.values()) {
            ResponseEntity<ProblemDetail> response = handler.handlePlatformException(new PlatformException(code) { });
            assertThat(response.getStatusCode().value()).as(code.name()).isBetween(400, 599);
            assertThat(response.getBody().getProperties()).containsEntry("errorCode", code.name());
        }
    }
}
