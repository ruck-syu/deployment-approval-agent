package com.deployagent.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    OpenAPI openApi() {
        return new OpenAPI().info(new Info()
                .title("Deployment Approval Agent")
                .version("v1")
                .description("An AI agent assesses deployment risk; deterministic policy rules decide whether a "
                        + "human must approve. All data is synthetic."));
    }
}
