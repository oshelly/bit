package com.platform.history.api.filter;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.platform.observability.LogContext;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class HttpDebugLoggingFilterTest {

    private final HttpDebugLoggingFilter filter = new HttpDebugLoggingFilter();
    private final Logger logger = (Logger) LoggerFactory.getLogger(HttpDebugLoggingFilter.class);
    private ListAppender<ILoggingEvent> events;
    private Level originalLevel;

    @BeforeEach
    void attach() {
        originalLevel = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        events = new ListAppender<>();
        events.start();
        logger.addAppender(events);
        LogContext.init("tid-http-1", "sid-http-1");
    }

    @AfterEach
    void detach() {
        logger.detachAppender(events);
        logger.setLevel(originalLevel);
        LogContext.clear();
    }

    private MockHttpServletRequest post(String uri, String body) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", uri);
        request.setContentType("application/json");
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        request.addHeader("Idempotency-Key", "key-42");
        return request;
    }

    private FilterChain echoing(String[] bodySeenByController, int status, String responseBody) {
        return (req, res) -> {
            bodySeenByController[0] = new String(req.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            ((jakarta.servlet.http.HttpServletResponse) res).setStatus(status);
            res.setContentType("application/json");
            res.getWriter().write(responseBody);
        };
    }

    private List<String> messages() {
        return events.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void logsIncomingRequestAndOutgoingResponseWithCorrelationIdsAndPassesBodiesThrough() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        String[] seen = new String[1];

        filter.doFilter(post("/api/v1/transfers", "{\"amount\":5}"), response, echoing(seen, 201, "{\"status\":\"PENDING\"}"));

        assertThat(seen[0]).isEqualTo("{\"amount\":5}");
        assertThat(response.getStatus()).isEqualTo(201);
        assertThat(response.getContentAsString()).isEqualTo("{\"status\":\"PENDING\"}");
        assertThat(messages()).hasSize(2);
        assertThat(messages().get(0)).contains("POST", "/api/v1/transfers", "Idempotency-Key=key-42", "{\"amount\":5}");
        assertThat(messages().get(1)).contains("201", "{\"status\":\"PENDING\"}");
        assertThat(events.list).allSatisfy(e -> {
            assertThat(e.getMDCPropertyMap()).containsEntry("TID", "tid-http-1").containsEntry("SID", "sid-http-1");
            assertThat(e.getLevel()).isEqualTo(Level.DEBUG);
        });
    }

    @Test
    void doesNothingAndStillPassesTheBodyThroughWhenDebugIsOff() throws Exception {
        logger.setLevel(Level.INFO);
        MockHttpServletResponse response = new MockHttpServletResponse();
        String[] seen = new String[1];

        filter.doFilter(post("/api/v1/transfers", "{\"amount\":5}"), response, echoing(seen, 200, "ok"));

        assertThat(events.list).isEmpty();
        assertThat(seen[0]).isEqualTo("{\"amount\":5}");
        assertThat(response.getContentAsString()).isEqualTo("ok");
    }

    @Test
    void skipsActuatorAndApiDocsNoise() throws Exception {
        for (String uri : List.of("/actuator/prometheus", "/v3/api-docs", "/swagger-ui/index.html")) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
            filter.doFilter(request, new MockHttpServletResponse(), echoing(new String[1], 200, "x"));
        }

        assertThat(events.list).isEmpty();
    }

    @Test
    void truncatesVeryLargeBodiesInTheLogButNotInTheResponse() throws Exception {
        String large = "x".repeat(5000);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(post("/api/v1/transfers", large), response, echoing(new String[1], 200, large));

        assertThat(messages().get(0)).contains("(truncated").doesNotContain(large);
        assertThat(messages().get(1)).contains("(truncated").doesNotContain(large);
        assertThat(response.getContentAsString()).isEqualTo(large);
    }

    @Test
    void logsTheResponseEvenWhenTheChainFails() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain failing = (req, res) -> {
            throw new jakarta.servlet.ServletException("boom");
        };

        try {
            filter.doFilter(post("/api/v1/transfers", "{}"), response, failing);
        } catch (jakarta.servlet.ServletException expected) {
            // the container maps it; the filter must not swallow it
        }

        assertThat(messages()).hasSize(2);
        assertThat(messages().get(1)).contains("failed");
    }

    @Test
    void authEndpointBodiesAreRedactedButStillPassedThrough() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        String[] seen = new String[1];
        String secretBody = "{\"phoneNumber\":\"+972501234567\",\"password\":\"Sup3r-Secret-pw\"}";

        filter.doFilter(post("/api/v1/auth/login", secretBody), response,
                echoing(seen, 200, "{\"token\":\"eyJ.secret.token\"}"));

        assertThat(seen[0]).isEqualTo(secretBody);
        assertThat(response.getContentAsString()).isEqualTo("{\"token\":\"eyJ.secret.token\"}");
        assertThat(messages()).hasSize(2);
        assertThat(messages().get(0)).contains("POST /api/v1/auth/login").contains("<redacted>")
                .doesNotContain("Sup3r").doesNotContain("501234567");
        assertThat(messages().get(1)).contains("200").contains("<redacted>").doesNotContain("eyJ");
    }

    @Test
    void phoneNumbersInTheQueryStringAreMasked() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/users/search");
        request.setQueryString("phone=%2B972501234567");

        filter.doFilter(request, new MockHttpServletResponse(), echoing(new String[1], 200, "{}"));

        assertThat(messages().get(0)).contains("phone=<masked>").doesNotContain("501234567");
    }

    @Test
    void theAuthorizationHeaderIsNeverLogged() throws Exception {
        MockHttpServletRequest request = post("/api/v1/transfers", "{}");
        request.addHeader("Authorization", "Bearer eyJ.very.secret");

        filter.doFilter(request, new MockHttpServletResponse(), echoing(new String[1], 200, "{}"));

        assertThat(messages()).noneMatch(message -> message.contains("eyJ.very.secret"));
    }

    @Test
    void userEndpointBodiesAreRedactedBecauseTheyCarryPersonalData() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/users/me");

        filter.doFilter(request, new MockHttpServletResponse(),
                echoing(new String[1], 200, "{\"phoneNumber\":\"+972501234567\",\"fullName\":\"Dana Levi\"}"));

        assertThat(messages()).noneMatch(message -> message.contains("501234567") || message.contains("Dana"));
        assertThat(messages().get(1)).contains("<redacted>");
    }
}
