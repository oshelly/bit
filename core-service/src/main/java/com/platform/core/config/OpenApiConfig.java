package com.platform.core.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI coreServiceOpenApi() {
        return new OpenAPI().info(new Info()
                .title("Bit Payments Platform API")
                .description("API for the Bit Payments Platform.")
                .version("0.1.0"));
    }
}
