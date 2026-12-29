package com.reboot.recycling;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class OpenApiConfig {
    @Bean
    OpenAPI recyclingOpenApi() {
        return new OpenAPI().info(new Info().title("REBOOT Recycling Service")
                .version("v1").description("Electronic recycling coordination API"));
    }
}
