package com.platform.identity.api.controller;

import com.platform.identity.api.advice.GlobalExceptionHandler;
import com.platform.identity.api.security.ProblemAccessDeniedHandler;
import com.platform.identity.api.security.ProblemAuthenticationEntryPoint;
import com.platform.identity.api.security.ProblemResponseWriter;
import com.platform.identity.config.ClockConfig;
import com.platform.identity.config.SecurityConfig;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Shared slice wiring for the controller tests: real security chain, real JWT, real error mapping. */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Import({SecurityConfig.class, ClockConfig.class, ProblemAuthenticationEntryPoint.class,
        ProblemAccessDeniedHandler.class, ProblemResponseWriter.class, GlobalExceptionHandler.class})
@TestPropertySource(properties = {
        "app.security.jwt.secret=test-secret-test-secret-test-secret-0123456789",
        "app.security.jwt.ttl=1h",
        "app.security.jwt.issuer=bit-p2p-app",
        "app.security.bcrypt-strength=4"})
@interface ApiTestSupport {
}
