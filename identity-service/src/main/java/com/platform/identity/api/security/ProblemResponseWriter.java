package com.platform.identity.api.security;

import com.platform.identity.api.advice.GlobalExceptionHandler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.identity.domain.exception.ErrorCode;
import com.platform.observability.LogContext;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * Writes RFC-7807 problems for failures raised inside the security filter chain, where
 * {@link GlobalExceptionHandler} never runs. Same body shape ({@code errorCode}, {@code tid}) and the same single
 * WARN line as every other 4xx. Only fixed messages are written: never token contents or the reason a JWT failed.
 */
@Component
public class ProblemResponseWriter {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProblemResponseWriter.class);

    private final ObjectMapper objectMapper;

    public ProblemResponseWriter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public void write(HttpServletResponse response, HttpStatus status, ErrorCode errorCode) throws IOException {
        LOGGER.warn("API error [{}]: {}", errorCode, errorCode.safeMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, errorCode.safeMessage());
        problem.setTitle(status.getReasonPhrase());
        problem.setProperty("tid", LogContext.getTid());
        problem.setProperty("errorCode", errorCode.name());
        response.setStatus(status.value());
        response.setContentType("application/problem+json");
        response.setCharacterEncoding("UTF-8");
        objectMapper.writeValue(response.getOutputStream(), problem);
    }
}
