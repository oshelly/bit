package com.platform.core.api;

import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.platform.core.UserFixture;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class UserApiIntegrationTest extends AbstractAuthIntegrationTest {

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    @Test
    void meReturnsExactlyTheProfileOfTheAuthenticatedUser() {
        String phone = UserFixture.randomPhone();
        JsonNode registered = register(phone, "Noa Cohen", PASSWORD, "Europe/London").getBody();

        ResponseEntity<JsonNode> response = getAs(registered.path("token").asText(), "/api/v1/users/me");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fieldNames(response.getBody())).containsExactlyInAnyOrder("userId", "phoneNumber", "fullName", "timeZone");
        assertThat(response.getBody().path("phoneNumber").asText()).isEqualTo(phone);
        assertThat(response.getBody().path("fullName").asText()).isEqualTo("Noa Cohen");
        assertThat(response.getBody().path("timeZone").asText()).isEqualTo("Europe/London");
    }

    @Test
    void meWithoutATokenIs401() {
        assertThat(get("/api/v1/users/me").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void aValidTokenOfAnUnknownUserIs401() {
        ResponseEntity<JsonNode> response = getAs(tokenFor(UUID.randomUUID()), "/api/v1/users/me");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo("AUTHENTICATION_FAILED");
    }

    @Test
    void searchFindsARegisteredUserInEitherPhoneFormatAndExposesOnlyThePublicFields() {
        String e164 = UserFixture.randomPhone();
        JsonNode target = register(e164, "Yael Mizrahi", PASSWORD, "Asia/Tokyo").getBody();
        String caller = registeredUser().path("token").asText();

        for (String query : new String[] {e164, "0" + e164.substring(4)}) {
            ResponseEntity<JsonNode> response = getAs(caller, "/api/v1/users/search?phone={phone}", query);

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(fieldNames(response.getBody())).containsExactlyInAnyOrder("userId", "fullName", "phoneNumber");
            assertThat(response.getBody().path("userId").asText()).isEqualTo(target.path("userId").asText());
            assertThat(response.getBody().path("fullName").asText()).isEqualTo("Yael Mizrahi");
            assertThat(response.getBody().path("phoneNumber").asText()).isEqualTo(e164);
        }
    }

    @Test
    void searchForAnUnknownPhoneIs404NamingThePhoneButTheLogLineIsMasked() {
        String caller = registeredUser().path("token").asText();
        String unknown = UserFixture.randomPhone();

        List<ILoggingEvent> events = captureLogs(() -> {
            ResponseEntity<JsonNode> response = getAs(caller, "/api/v1/users/search?phone={phone}", unknown);

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(response.getBody().path("errorCode").asText()).isEqualTo("RESOURCE_NOT_FOUND");
            assertThat(response.getBody().path("detail").asText())
                    .isEqualTo("User with phone number " + unknown + " was not found.");
        });

        assertThat(events).anySatisfy(event -> assertThat(event.getFormattedMessage()).matches(
                "API error \\[RESOURCE_NOT_FOUND\\]: User with phone number \\+9725\\d\\*{5}\\d{2} was not found\\."));
        assertThat(events).noneSatisfy(event -> assertThat(event.getFormattedMessage()).contains(unknown));
    }

    @Test
    void searchValidatesTheParameter() {
        String caller = registeredUser().path("token").asText();

        ResponseEntity<JsonNode> missing = getAs(caller, "/api/v1/users/search");
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(missing.getBody().path("detail").asText()).isEqualTo("Missing required parameter: phone");

        ResponseEntity<JsonNode> malformed = getAs(caller, "/api/v1/users/search?phone=12ab");
        assertThat(malformed.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(malformed.getBody().path("errors").has("phone")).isTrue();
        assertThat(malformed.getBody().toString()).doesNotContain("12ab");
    }

    @Test
    void searchRequiresAToken() {
        assertThat(get("/api/v1/users/search?phone=972501234567").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}
