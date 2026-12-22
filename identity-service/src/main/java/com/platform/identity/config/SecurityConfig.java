package com.platform.identity.config;

import com.platform.identity.api.security.ProblemAccessDeniedHandler;
import com.platform.identity.api.security.ProblemAuthenticationEntryPoint;
import com.platform.identity.domain.port.PasswordHasher;
import com.platform.identity.domain.port.TokenIssuer;
import com.platform.identity.security.BcryptPasswordHasher;
import com.platform.identity.security.JwtKeys;
import com.platform.identity.security.JwtProperties;
import com.platform.identity.security.JwtTokenIssuer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

import java.time.Clock;

/**
 * Stateless JWT (HS256) security. Public: auth endpoints, API docs, health and Prometheus. Every other
 * {@code /api/v1/**} path needs a valid bearer token; anything not listed is denied. Rejections are rendered as
 * RFC-7807 problems by the handlers in {@code api}.
 */
@Configuration
@EnableConfigurationProperties(JwtProperties.class)
public class SecurityConfig {

    private static final Logger LOGGER = LoggerFactory.getLogger(SecurityConfig.class);
    private static final String DEV_SECRET_MARKER = "dev-only";

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, ProblemAuthenticationEntryPoint entryPoint,
                                            ProblemAccessDeniedHandler accessDeniedHandler, JwtDecoder jwtDecoder)
            throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers("/api/v1/auth/**", "/swagger-ui/**", "/swagger-ui.html", "/v3/api-docs/**",
                                "/actuator/health", "/actuator/health/**", "/actuator/prometheus", "/error")
                        .permitAll()
                        .requestMatchers("/api/v1/**").authenticated()
                        .anyRequest().denyAll())
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .oauth2ResourceServer(resource -> resource
                        .jwt(jwt -> jwt.decoder(jwtDecoder))
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(accessDeniedHandler));
        return http.build();
    }

    @Bean
    JwtDecoder jwtDecoder(JwtProperties properties) {
        if (properties.secret().contains(DEV_SECRET_MARKER)) {
            LOGGER.warn("JWT signing secret is the development default. Inject JWT_SECRET from a secret manager in production.");
        }
        return JwtKeys.decoder(properties);
    }

    @Bean
    TokenIssuer tokenIssuer(JwtProperties properties, Clock clock) {
        return new JwtTokenIssuer(properties, clock);
    }

    @Bean
    PasswordHasher passwordHasher(
            @Value("${app.security.bcrypt-strength:" + BcryptPasswordHasher.DEFAULT_STRENGTH + "}") int strength) {
        return new BcryptPasswordHasher(strength);
    }
}
