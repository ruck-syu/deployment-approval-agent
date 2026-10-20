package com.deployagent.context.mock;

import com.deployagent.context.TestResults;
import com.deployagent.context.TestResultsTool;
import com.deployagent.deployment.DeploymentRequest;
import org.springframework.stereotype.Component;

@Component
public class MockTestResultsTool implements TestResultsTool {

    private final MockContextStore store;

    public MockTestResultsTool(MockContextStore store) {
        this.store = store;
    }

    @Override
    public TestResults getTestResults(DeploymentRequest deployment) {
        MockContextStore.TestFixture t = store.commit(deployment.commitRef()).tests();
        if (t == null || Boolean.FALSE.equals(t.available())) {
            return TestResults.unavailable();
        }
        return new TestResults(true, t.passed(), t.failed(), t.skipped(), t.coverageDelta());
    }
}
