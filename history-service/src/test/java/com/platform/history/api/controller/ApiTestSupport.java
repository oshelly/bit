package com.platform.history.api.controller;

import com.platform.history.api.advice.GlobalExceptionHandler;
import com.platform.history.api.security.ProblemAccessDeniedHandler;
import com.platform.history.api.security.ProblemAuthenticationEntryPoint;
import com.platform.history.api.security.ProblemResponseWriter;
import com.platform.history.config.SecurityConfig;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Shared slice wiring for the controller tests: real security chain, real JWT validation, real error mapping. */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Import({SecurityConfig.class, ProblemAuthenticationEntryPoint.class, ProblemAccessDeniedHandler.class,
        ProblemResponseWriter.class, GlobalExceptionHandler.class})
@TestPropertySource(properties = {
        "app.security.jwt.secret=test-secret-test-secret-test-secret-0123456789",
        "app.security.jwt.ttl=1h",
        "app.security.jwt.issuer=bit-p2p-app"})
@interface ApiTestSupport {
}
