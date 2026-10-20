package com.deployagent.context.mock;

import com.deployagent.context.Incident;
import com.deployagent.context.IncidentTool;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Component;

/** Fixture incidents are stored as "days ago" so the demo data never goes stale. */
@Component
public class MockIncidentTool implements IncidentTool {

    private final MockContextStore store;
    private final Clock clock;

    public MockIncidentTool(MockContextStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    @Override
    public List<Incident> getRecentIncidents(String service) {
        Instant now = clock.instant();
        return store.service(service).map(MockContextStore.ServiceFixture::incidents).orElse(List.of()).stream()
                .filter(i -> i.daysAgo() <= LOOKBACK_DAYS)
                .sorted(Comparator.comparingInt(MockContextStore.IncidentFixture::daysAgo))
                .map(i -> new Incident(i.id(), i.severity(), i.title(), now.minus(Duration.ofDays(i.daysAgo()))))
                .toList();
    }
}
