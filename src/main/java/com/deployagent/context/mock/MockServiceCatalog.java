package com.deployagent.context.mock;

import com.deployagent.context.ServiceCatalog;
import com.deployagent.context.ServiceInfo;
import org.springframework.stereotype.Component;

@Component
public class MockServiceCatalog implements ServiceCatalog {

    private final MockContextStore store;

    public MockServiceCatalog(MockContextStore store) {
        this.store = store;
    }

    @Override
    public ServiceInfo getServiceTier(String service) {
        return store.service(service)
                .map(s -> new ServiceInfo(service, s.tier(), true))
                // Unknown services get the strictest tier: an unregistered service must not look low-risk.
                .orElseGet(() -> new ServiceInfo(service, 1, false));
    }
}
