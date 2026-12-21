package com.platform.core.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.ExternalDocumentation;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.tags.Tag;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.annotation.AuthenticationPrincipal;

import java.util.List;

/**
 * OpenAPI metadata: general description, the bearer JWT scheme (Swagger UI "Authorize" button), the shared
 * RFC-7807 error schema and the common 401 response. Per-endpoint documentation lives on the controllers.
 */
@Configuration
public class OpenApiConfig {

    public static final String BEARER_AUTH = "bearerAuth";
    public static final String PROBLEM_SCHEMA = "ProblemDetail";
    static final String PROBLEM_MEDIA_TYPE = "application/problem+json";

    static {
        // The authenticated user is injected from the JWT; it is not part of the HTTP contract.
        SpringDocUtils.getConfig().addAnnotationsToIgnore(AuthenticationPrincipal.class);
    }

    @Bean
    public OpenAPI coreServiceOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Bit Payments Platform API")
                        .version("0.1.0")
                        .description("""
                                Single-currency (`ILS`) peer-to-peer payments: registration with an automatic funded wallet, \
                                transfers by phone number, payment requests and a paginated transaction history.

                                **Try it out in 3 steps**
                                1. Call `POST /api/v1/auth/register` (the prefilled example works as is; use a phone number \
                                nobody registered yet). The response contains a `token`.
                                2. Click **Authorize** (top right), paste the token (no `Bearer ` prefix) and confirm.
                                3. Call any other endpoint. For `POST /transfers`, `POST /payment-requests` and \
                                `POST /payment-requests/{requestId}/accept` also send a unique `Idempotency-Key` \
                                (any string up to 64 characters, for example a UUID).

                                **Conventions**
                                - Versioning: URI versioning, everything lives under `/api/v1`.
                                - Authentication: stateless JWT (HS256) in `Authorization: Bearer <token>`. Only `/api/v1/auth/**` is public.
                                - Money: decimal string or number with at most 4 decimal places; only `ILS` is supported.
                                - Phone numbers: international `+9725XXXXXXXX` or local `05XXXXXXXX` (normalized to international).
                                - Idempotency: the same `Idempotency-Key` with the same payload replays the stored result \
                                (`200`); with a different payload it is `409 IDEMPOTENCY_KEY_REUSED`.
                                - Errors: RFC-7807 `application/problem+json` with `errorCode` and `tid` (the correlation id to quote \
                                when reporting a problem). The `400` family also carries an `errors` map naming each bad field.
                                """)
                        )
                .externalDocs(new ExternalDocumentation()
                        .description("Design, architecture and runbook (README.md, DESIGN.md, ARCHITECTURE.md in the repository)"))
                .tags(List.of(
                        new Tag().name("Authentication").description("Public. Register a user (creates the wallet and credits the welcome balance) and log in."),
                        new Tag().name("Users").description("The caller's profile and lookup of another user by phone number."),
                        new Tag().name("Wallet").description("The caller's own wallet and balance."),
                        new Tag().name("Transfers").description("Send money to another user by phone number."),
                        new Tag().name("Transactions").description("Paginated history of the caller's wallet and lookup of one transaction."),
                        new Tag().name("Payment Requests").description("Ask another user for money; only the payer can accept (money moves atomically) or reject.")))
                .components(new Components().addSecuritySchemes(BEARER_AUTH, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description("JWT returned by `POST /api/v1/auth/register` or `POST /api/v1/auth/login` "
                                + "(field `token`). Paste only the token; Swagger UI adds the `Bearer ` prefix.")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH));
    }

    /** Registers the RFC-7807 error schema that every 4xx and 5xx response refers to. */
    @Bean
    public OpenApiCustomizer problemDetailSchemaCustomizer() {
        return openApi -> {
            Components components = openApi.getComponents() == null ? new Components() : openApi.getComponents();
            openApi.setComponents(components);
            Schema<?> problem = new ObjectSchema()
                    .description("RFC-7807 problem detail returned for every error (media type application/problem+json).")
                    .addProperty("type", new StringSchema().description("Problem type URI; `about:blank` for these errors.").example("about:blank"))
                    .addProperty("title", new StringSchema().description("Short HTTP status title.").example("Unprocessable Entity"))
                    .addProperty("status", new IntegerSchema().description("HTTP status code.").example(422))
                    .addProperty("detail", new StringSchema().description("Safe, specific explanation. Never contains internals, SQL or secrets.")
                            .example("Insufficient funds for this operation."))
                    .addProperty("instance", new StringSchema().description("Request path.").example("/api/v1/transfers"))
                    .addProperty("errorCode", new StringSchema().description("Stable machine-readable error code.")
                            .example("INSUFFICIENT_FUNDS"))
                    .addProperty("tid", new StringSchema().description("Correlation id of the request; quote it when reporting a problem.")
                            .example("9f4c2b7e1a3d4c58"))
                    .addProperty("errors", new ObjectSchema().description("Only on 400: map of the offending field, header or parameter to its problem.")
                            .additionalProperties(new StringSchema()).example(java.util.Map.of("amount", "must be greater than 0")));
            components.addSchemas(PROBLEM_SCHEMA, problem);
        };
    }

    /**
     * Points every 4xx and 5xx response at the shared {@code ProblemDetail} schema and documents the {@code 401} that
     * the security filter chain returns for every endpoint outside {@code /api/v1/auth/**}.
     */
    @Bean
    public OperationCustomizer problemResponsesCustomizer() {
        return (operation, handlerMethod) -> {
            boolean publicEndpoint = handlerMethod.getBeanType().getSimpleName().equals("AuthController");
            if (operation.getResponses() == null) {
                operation.setResponses(new io.swagger.v3.oas.models.responses.ApiResponses());
            }
            if (!publicEndpoint && !operation.getResponses().containsKey("401")) {
                operation.getResponses().addApiResponse("401", new ApiResponse()
                        .description("Missing, malformed, expired or forged bearer token. `errorCode` is `AUTHENTICATION_FAILED`."));
            }
            operation.getResponses().forEach((code, response) -> {
                // springdoc copies the success body schema onto responses without content; errors are always ProblemDetail.
                if (code.startsWith("4") || code.startsWith("5")) {
                    response.setContent(problemContent());
                }
            });
            return operation;
        };
    }

    private static Content problemContent() {
        return new Content().addMediaType(PROBLEM_MEDIA_TYPE,
                new MediaType().schema(new Schema<>().$ref("#/components/schemas/" + PROBLEM_SCHEMA)));
    }
}
