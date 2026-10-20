package com.deployagent.context.mock;

import com.deployagent.context.DiffSummary;
import com.deployagent.context.DiffTool;
import com.deployagent.deployment.DeploymentRequest;
import org.springframework.stereotype.Component;

@Component
public class MockDiffTool implements DiffTool {

    public static final String SOURCE = "mock";

    private final MockContextStore store;

    public MockDiffTool(MockContextStore store) {
        this.store = store;
    }

    @Override
    public DiffSummary getDiff(DeploymentRequest deployment) {
        // A fixture without files stands in for a provider outage, e.g. GitHub being unreachable.
        var files = store.commit(deployment.commitRef()).files();
        return files == null ? DiffSummary.unavailable(SOURCE) : DiffSummary.fromChanges(files, SOURCE);
    }
}
