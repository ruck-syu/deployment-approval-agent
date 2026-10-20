package com.deployagent.context;

/**
 * @param tier  1 (most critical) to 3
 * @param known false when the service is not in the catalog; unknown services are treated as tier 1
 */
public record ServiceInfo(String service, int tier, boolean known) {
}
