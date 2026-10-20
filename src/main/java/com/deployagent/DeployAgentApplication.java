package com.deployagent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class DeployAgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(DeployAgentApplication.class, args);
    }
}
