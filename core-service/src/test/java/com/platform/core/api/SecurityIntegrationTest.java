package com.platform.core.api;

import com.platform.core.api.security.ProblemResponseWriter;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.platform.core.security.JwtProperties;
import com.platform.core.TestJwtIssuer;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Every non-public /api/v1 endpoint needs a valid HS256 bearer token; failures are RFC-7807 JSON with a tid. */
@org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability
class SecurityIntegrationTest extends AbstractApiIntegrationTest {

    private static final String PROTECTED = "/api/v1/transactions/";

    @Autowired
    private JwtProperties jwtProperties;

    @Value("${app.security.jwt.secret}")
    private String secret;

    private ResponseEntity<JsonNode> call(String path, String authorization, String tid) {
        HttpHeaders headers = new HttpHeaders();
        if (authorization != null) {
            headers.set(HttpHeaders.AUTHORIZATION, authorization);
        }
        if (tid != null) {
            headers.set("X-TID", tid);
        }
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private void assertUnauthorized(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getHeaders().getContentType().toString()).startsWith("application/problem+json");
        assertThat(response.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE)).startsWith("Bearer");
        JsonNode body = response.getBody();
        assertThat(body.path("status").asInt()).isEqualTo(401);
        assertThat(body.path("errorCode").asText()).isEqualTo("AUTHENTICATION_FAILED");
        assertThat(body.path("detail").asText()).isEqualTo("Authentication failed.");
        assertThat(body.path("tid").asText()).isNotBlank();
        assertThat(body.toString()).doesNotContain("Jwt").doesNotContain("expired").doesNotContain("nimbus")
                .doesNotContain("com.platform").doesNotContain("Exception");
    }

    private String tokenWith(JwtProperties properties, Clock clock) {
        return new TestJwtIssuer(properties, clock).issue(UUID.randomUUID());
    }

    @Test
    void protectedEndpointWithoutATokenIs401ProblemJson() {
        assertUnauthorized(call(PROTECTED + UUID.randomUUID(), null, null));
    }

    @Test
    void garbageTokenIs401() {
        assertUnauthorized(call(PROTECTED + UUID.randomUUID(), "Bearer not.a.jwt", null));
        assertUnauthorized(call(PROTECTED + UUID.randomUUID(), "Bearer ", null));
        assertUnauthorized(call(PROTECTED + UUID.randomUUID(), "Basic dXNlcjpwYXNz", null));
    }

    @Test
    void expiredTokenIs401() {
        Clock past = Clock.fixed(Instant.now().minus(Duration.ofHours(3)), ZoneOffset.UTC);
        assertUnauthorized(call(PROTECTED + UUID.randomUUID(), "Bearer " + tokenWith(jwtProperties, past), null));
    }

    @Test
    void tokenSignedWithAnotherSecretIs401() {
        JwtProperties forged = new JwtProperties("forged-secret-which-is-32-bytes-long!!!", Duration.ofHours(1),
                jwtProperties.issuer());
        assertUnauthorized(call(PROTECTED + UUID.randomUUID(),
                "Bearer " + tokenWith(forged, Clock.systemUTC()), null));
    }

    @Test
    void tokenFromAnotherIssuerIs401() {
        JwtProperties other = new JwtProperties(secret, Duration.ofHours(1), "someone-else");
        assertUnauthorized(call(PROTECTED + UUID.randomUUID(), "Bearer " + tokenWith(other, Clock.systemUTC()), null));
    }

    @Test
    void unsignedAlgNoneTokenIs401() {
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String header = encoder.encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
        String payload = encoder.encodeToString(("{\"sub\":\"" + UUID.randomUUID() + "\",\"iss\":\""
                + jwtProperties.issuer() + "\",\"exp\":" + (Instant.now().getEpochSecond() + 3600) + "}")
                .getBytes(StandardCharsets.UTF_8));
        assertUnauthorized(call(PROTECTED + UUID.randomUUID(), "Bearer " + header + "." + payload + ".", null));
    }

    @Test
    void validTokenReachesTheController() {
        ResponseEntity<JsonNode> response = call(PROTECTED + UUID.randomUUID(),
                "Bearer " + tokenFor(UUID.randomUUID()), null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo("RESOURCE_NOT_FOUND");
    }

    @Test
    void unauthorizedBodyAndResponseHeaderCarryTheCallersTid() {
        ResponseEntity<JsonNode> response = call(PROTECTED + UUID.randomUUID(), null, "sec-tid-42");

        assertThat(response.getBody().path("tid").asText()).isEqualTo("sec-tid-42");
        assertThat(response.getHeaders().getFirst("X-TID")).isEqualTo("sec-tid-42");
    }

    @Test
    void everyRejectionIsLoggedOnceAtWarnWithTheTid() {
        Logger logger = (Logger) LoggerFactory.getLogger(ProblemResponseWriter.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            call(PROTECTED + UUID.randomUUID(), null, "sec-tid-log");

            assertThat(appender.list).hasSize(1);
            ILoggingEvent event = appender.list.get(0);
            assertThat(event.getLevel().toString()).isEqualTo("WARN");
            assertThat(event.getFormattedMessage()).isEqualTo("API error [AUTHENTICATION_FAILED]: Authentication failed.");
            assertThat(event.getMDCPropertyMap()).containsEntry("TID", "sec-tid-log");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void authenticatedCallerOnANonApiPathIs403ProblemJson() {
        ResponseEntity<JsonNode> response = call("/internal/anything", "Bearer " + tokenFor(UUID.randomUUID()), "sec-tid-403");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo("ACCESS_DENIED");
        assertThat(response.getBody().path("tid").asText()).isEqualTo("sec-tid-403");
    }

    @Test
    void anonymousCallerOnANonApiPathIs401() {
        assertUnauthorized(call("/internal/anything", null, null));
    }

    @Test
    void publicInfrastructureAndDocumentationPathsNeedNoToken() {
        for (String path : new String[] {"/actuator/health", "/actuator/health/liveness", "/actuator/prometheus",
                "/v3/api-docs", "/swagger-ui/index.html"}) {
            ResponseEntity<String> response = rest.getForEntity(path, String.class);
            assertThat(response.getStatusCode().value()).as(path).isEqualTo(200);
        }
    }

    @Test
    void authEndpointsDoNotExistHereAnymoreAndRequireAToken() {
        // Credentials and tokens belong to identity-service: an unauthenticated login call is simply a protected path here.
        assertThat(post("/api/v1/auth/login", "{}", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void otherActuatorEndpointsAreNotPublic() {
        assertThat(rest.getForEntity("/actuator/env", String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void noSessionCookieIsEverIssued() {
        ResponseEntity<JsonNode> response = call(PROTECTED + UUID.randomUUID(), "Bearer " + tokenFor(UUID.randomUUID()), null);
        assertThat(response.getHeaders().get(HttpHeaders.SET_COOKIE)).isNull();
    }
}
