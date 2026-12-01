package com.deployagent.demo;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param enabled  shortens approval timeouts and swaps in the mock executor, so nothing real is ever deployed
 * @param autoSeed on startup, seed the demo scenarios if there are no deployments yet (demo mode only)
 */
@ConfigurationProperties("app.demo")
public record DemoProperties(@DefaultValue("true") boolean enabled, @DefaultValue("false") boolean autoSeed) {
}
