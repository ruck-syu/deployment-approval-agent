package com.deployagent.policy;

import com.deployagent.assessment.RiskLevel;
import com.deployagent.context.TestResults;
import com.deployagent.deployment.Environment;
import java.time.Instant;

/** Test-only builder so each rule test can state just the field it varies. */
class PolicyInputBuilder {

    private Environment environment;
    private int serviceTier;
    private TestResults tests;
    private double riskScore;
    private RiskLevel riskLevel;
    private double confidence;
    private Instant scheduledFor;
    private boolean humanAlreadyInvolved;

    PolicyInputBuilder environment(Environment v) {
        environment = v;
        return this;
    }

    PolicyInputBuilder serviceTier(int v) {
        serviceTier = v;
        return this;
    }

    PolicyInputBuilder tests(TestResults v) {
        tests = v;
        return this;
    }

    PolicyInputBuilder risk(double score, RiskLevel level) {
        riskScore = score;
        riskLevel = level;
        return this;
    }

    PolicyInputBuilder confidence(double v) {
        confidence = v;
        return this;
    }

    PolicyInputBuilder scheduledFor(Instant v) {
        scheduledFor = v;
        return this;
    }

    PolicyInputBuilder humanAlreadyInvolved(boolean v) {
        humanAlreadyInvolved = v;
        return this;
    }

    PolicyInput build() {
        return new PolicyInput(environment, serviceTier, tests, riskScore, riskLevel, confidence, scheduledFor,
                humanAlreadyInvolved);
    }
}
