package com.platform.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

class CoreServiceApplicationTests extends AbstractIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void healthIsUpAndEchoesCorrelationHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-TID", "smoke-test-tid");
        headers.set("X-SID", "smoke-test-sid");

        ResponseEntity<JsonNode> response = restTemplate.exchange(
                "/actuator/health",
                HttpMethod.GET,
                new HttpEntity<>(headers),
                JsonNode.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().path("status").asText()).isEqualTo("UP");
        assertThat(response.getHeaders().getFirst("X-TID")).isEqualTo("smoke-test-tid");
        assertThat(response.getHeaders().getFirst("X-SID")).isEqualTo("smoke-test-sid");
    }

    @Test
    void openApiDocumentIsAvailableWithConfiguredMetadata() throws Exception {
        ResponseEntity<String> response = restTemplate.getForEntity("/v3/api-docs", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode document = objectMapper.readTree(response.getBody());
        assertThat(document.path("info").path("title").asText()).isEqualTo("Bit Payments Platform API");
        assertThat(document.path("info").path("description").asText())
                .contains("Try it out in 3 steps").contains("Idempotency-Key");
        assertThat(document.path("components").path("securitySchemes").path("bearerAuth").path("scheme").asText())
                .isEqualTo("bearer");
        assertThat(document.path("components").path("schemas").has("ProblemDetail")).isTrue();
    }
}
