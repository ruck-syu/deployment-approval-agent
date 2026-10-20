package com.deployagent.context;

/** Context tool: how critical a service is. */
public interface ServiceCatalog {

    /** Never null; a service missing from the catalog comes back as tier 1 with {@code known = false}. */
    ServiceInfo getServiceTier(String service);
}
