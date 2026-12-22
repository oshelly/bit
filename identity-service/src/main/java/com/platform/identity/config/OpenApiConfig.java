package com.platform.identity.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI metadata and the {@code bearerAuth} JWT scheme (Swagger UI "Authorize" button). Protected controllers opt in
 * with {@code @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)}; the auth endpoints stay public.
 */
@Configuration
public class OpenApiConfig {

    public static final String BEARER_AUTH = "bearerAuth";

    @Bean
    public OpenAPI identityServiceOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Bit Payments Identity API")
                        .version("0.1.0")
                        .description("Registration, login and user lookup. Registration saves the user as `PROVISIONING`; "
                                + "the wallet is provisioned asynchronously by core-service and the user becomes `ACTIVE`."))
                .components(new Components().addSecuritySchemes(BEARER_AUTH, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description("JWT returned by `POST /api/v1/auth/register` or `POST /api/v1/auth/login` "
                                + "(field `token`). Paste only the token; Swagger UI adds the `Bearer ` prefix.")));
    }
}
