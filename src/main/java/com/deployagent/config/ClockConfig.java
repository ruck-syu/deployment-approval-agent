package com.deployagent.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ClockConfig {

    /** Every time-dependent component takes this Clock so tests can pin "now". */
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
