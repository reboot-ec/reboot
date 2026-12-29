package com.reboot.recycling;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class OpenApiConfig {
    @Bean
    OpenAPI recyclingOpenApi() {
        throw new UnsupportedOperationException("RED: Recycling OpenAPI metadata is not implemented");
    }
}
