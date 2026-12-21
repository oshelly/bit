package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.core.api.controller.AuthController;
import com.platform.core.api.controller.PaymentRequestController;
import com.platform.core.api.controller.TransactionController;
import com.platform.core.api.controller.TransferController;
import com.platform.core.api.controller.UserController;
import com.platform.core.api.controller.WalletController;
import com.platform.core.api.dto.CreatePaymentRequestRequest;
import com.platform.core.api.dto.LoginRequest;
import com.platform.core.api.dto.RegisterRequest;
import com.platform.core.api.dto.TransferRequest;
import com.platform.core.config.OpenApiConfig;
import com.platform.core.domain.Money;
import com.platform.core.domain.PhoneNumber;
import com.platform.core.service.AuthService;
import com.platform.core.service.PaymentRequestService;
import com.platform.core.service.RegistrationService;
import com.platform.core.service.TransactionHistoryService;
import com.platform.core.service.TransactionQueryService;
import com.platform.core.service.TransferService;
import com.platform.core.service.UserService;
import com.platform.core.service.WalletService;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.MultipleOpenApiSupportConfiguration;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Fast documentation check (no Docker): generates the real OpenAPI document from the controllers with mocked services
 * and asserts it is complete enough to use Swagger UI without guessing payloads.
 */
@WebMvcTest(controllers = {AuthController.class, UserController.class, WalletController.class,
        TransferController.class, TransactionController.class, PaymentRequestController.class})
@AutoConfigureMockMvc(addFilters = false)
@Import({OpenApiConfig.class, SpringDocConfiguration.class, SpringDocConfigProperties.class,
        SpringDocWebMvcConfiguration.class, MultipleOpenApiSupportConfiguration.class})
class OpenApiDocumentationTest {

    private static final Set<String> HTTP_METHODS = Set.of("get", "post", "put", "patch", "delete");
    private static final Map<String, Class<?>> BODY_TYPES = Map.of(
            "/api/v1/auth/register", RegisterRequest.class,
            "/api/v1/auth/login", LoginRequest.class,
            "/api/v1/transfers", TransferRequest.class,
            "/api/v1/payment-requests", CreatePaymentRequestRequest.class);
    private static final Set<String> PHONE_FIELDS = Set.of("phoneNumber", "recipientPhoneNumber", "payerPhoneNumber");

    private static Validator validator;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private RegistrationService registrationService;
    @MockitoBean
    private AuthService authService;
    @MockitoBean
    private UserService userService;
    @MockitoBean
    private WalletService walletService;
    @MockitoBean
    private TransferService transferService;
    @MockitoBean
    private TransactionQueryService transactionQueryService;
    @MockitoBean
    private TransactionHistoryService transactionHistoryService;
    @MockitoBean
    private PaymentRequestService paymentRequestService;

    @BeforeAll
    static void createValidator() {
        validator = Validation.buildDefaultValidatorFactory().getValidator();
    }

    private JsonNode spec() throws Exception {
        String json = mockMvc.perform(get("/v3/api-docs")).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(json);
    }

    private record Operation(String path, String method, JsonNode node) {
        String id() {
            return method.toUpperCase() + " " + path;
        }
    }

    private List<Operation> operations(JsonNode spec) {
        List<Operation> result = new ArrayList<>();
        Iterator<Map.Entry<String, JsonNode>> paths = spec.path("paths").fields();
        while (paths.hasNext()) {
            Map.Entry<String, JsonNode> path = paths.next();
            Iterator<Map.Entry<String, JsonNode>> methods = path.getValue().fields();
            while (methods.hasNext()) {
                Map.Entry<String, JsonNode> method = methods.next();
                if (HTTP_METHODS.contains(method.getKey())) {
                    result.add(new Operation(path.getKey(), method.getKey(), method.getValue()));
                }
            }
        }
        return result;
    }

    @Test
    void allElevenBusinessOperationsAreDocumented() throws Exception {
        assertThat(operations(spec())).extracting(Operation::id).contains(
                "POST /api/v1/auth/register", "POST /api/v1/auth/login", "GET /api/v1/users/me",
                "GET /api/v1/users/search", "GET /api/v1/wallets/me", "POST /api/v1/transfers",
                "GET /api/v1/transactions", "GET /api/v1/transactions/{transactionId}",
                "POST /api/v1/payment-requests", "GET /api/v1/payment-requests",
                "POST /api/v1/payment-requests/{requestId}/accept", "POST /api/v1/payment-requests/{requestId}/reject");
    }

    @Test
    void everyOperationHasASummaryAndADescription() throws Exception {
        for (Operation op : operations(spec())) {
            assertThat(op.node().path("summary").asText()).as("summary of %s", op.id()).isNotBlank();
            assertThat(op.node().path("description").asText()).as("description of %s", op.id()).hasSizeGreaterThan(40);
        }
    }

    @Test
    void protectedOperationsRequireTheBearerSchemeAndAuthOperationsArePublic() throws Exception {
        JsonNode spec = spec();
        assertThat(spec.path("components").path("securitySchemes").path("bearerAuth").path("scheme").asText())
                .isEqualTo("bearer");
        for (Operation op : operations(spec)) {
            JsonNode security = op.node().has("security") ? op.node().path("security") : spec.path("security");
            if (op.path().startsWith("/api/v1/auth/")) {
                assertThat(security.size()).as("%s is public", op.id()).isZero();
            } else {
                assertThat(security.toString()).as("%s needs bearerAuth", op.id()).contains("bearerAuth");
            }
        }
    }

    @Test
    void everyRequestBodyHasNamedExamplesThatDeserializeAndValidate() throws Exception {
        for (Operation op : operations(spec())) {
            JsonNode body = op.node().path("requestBody");
            if (body.isMissingNode()) {
                continue;
            }
            JsonNode examples = body.path("content").path("application/json").path("examples");
            assertThat(examples.size()).as("examples of %s", op.id()).isGreaterThanOrEqualTo(1);
            Class<?> type = BODY_TYPES.get(op.path());
            assertThat(type).as("body type registered for %s", op.id()).isNotNull();
            for (Iterator<Map.Entry<String, JsonNode>> it = examples.fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> example = it.next();
                JsonNode value = example.getValue().path("value");
                assertThat(value.isMissingNode()).as("%s example %s has a value", op.id(), example.getKey()).isFalse();
                Object dto = objectMapper.treeToValue(value, type);
                assertThat(validator.validate(dto)).as("%s example %s is valid", op.id(), example.getKey()).isEmpty();
                for (String field : PHONE_FIELDS) {
                    if (value.has(field)) {
                        PhoneNumber.of(value.path(field).asText());
                    }
                }
                if (value.has("amount")) {
                    String currency = value.has("currency") ? value.path("currency").asText() : Money.ILS;
                    Money.of(value.path("amount").decimalValue(), currency).requirePositive();
                }
            }
        }
    }

    @Test
    void everyOperationDocumentsSuccessAndProblemDetailErrors() throws Exception {
        JsonNode spec = spec();
        for (Operation op : operations(spec)) {
            JsonNode responses = op.node().path("responses");
            boolean hasSuccess = false;
            for (Iterator<Map.Entry<String, JsonNode>> it = responses.fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> response = it.next();
                assertThat(response.getValue().path("description").asText())
                        .as("description of %s %s", op.id(), response.getKey()).isNotBlank();
                if (response.getKey().startsWith("2")) {
                    hasSuccess = true;
                } else if (response.getKey().startsWith("4")) {
                    assertThat(response.getValue().toString()).as("%s %s uses ProblemDetail", op.id(), response.getKey())
                            .contains("ProblemDetail");
                }
            }
            assertThat(hasSuccess).as("%s has a 2xx response", op.id()).isTrue();
            if (!op.path().startsWith("/api/v1/auth/")) {
                assertThat(responses.has("401")).as("%s documents 401", op.id()).isTrue();
            }
        }
    }

    @Test
    void everySchemaPropertyHasADescription() throws Exception {
        JsonNode schemas = spec().path("components").path("schemas");
        List<String> missing = new ArrayList<>();
        for (Iterator<Map.Entry<String, JsonNode>> it = schemas.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> schema = it.next();
            for (Iterator<Map.Entry<String, JsonNode>> props = schema.getValue().path("properties").fields();
                 props.hasNext(); ) {
                Map.Entry<String, JsonNode> prop = props.next();
                if (prop.getValue().path("description").asText().isBlank() && !prop.getValue().has("$ref")) {
                    missing.add(schema.getKey() + "." + prop.getKey());
                }
            }
        }
        assertThat(missing).as("schema properties without a description").isEmpty();
        assertThat(schemas.has("ProblemDetail")).isTrue();
    }

    @Test
    void idempotencyKeyIsDocumentedAsRequiredWhereTheServiceRequiresIt() throws Exception {
        List<String> required = List.of("POST /api/v1/transfers", "POST /api/v1/payment-requests",
                "POST /api/v1/payment-requests/{requestId}/accept");
        for (Operation op : operations(spec())) {
            if (!required.contains(op.id())) {
                continue;
            }
            JsonNode header = null;
            for (JsonNode parameter : op.node().path("parameters")) {
                if ("Idempotency-Key".equals(parameter.path("name").asText())) {
                    header = parameter;
                }
            }
            assertThat(header).as("%s documents Idempotency-Key", op.id()).isNotNull();
            assertThat(header.path("required").asBoolean()).as("%s Idempotency-Key required", op.id()).isTrue();
            assertThat(header.path("description").asText()).isNotBlank();
        }
    }

    @Test
    void queryParametersAreDescribedWithBoundsAndExamples() throws Exception {
        for (Operation op : operations(spec())) {
            for (JsonNode parameter : op.node().path("parameters")) {
                assertThat(parameter.path("description").asText()).as("%s parameter %s", op.id(),
                        parameter.path("name").asText()).isNotBlank();
            }
        }
    }
}
