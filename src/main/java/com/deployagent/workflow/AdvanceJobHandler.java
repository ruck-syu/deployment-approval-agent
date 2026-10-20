package com.deployagent.workflow;

import com.deployagent.deployment.ConcurrentTransitionException;
import com.deployagent.job.Job;
import com.deployagent.job.JobHandler;
import com.deployagent.job.JobType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class AdvanceJobHandler implements JobHandler {

    private static final Logger log = LoggerFactory.getLogger(AdvanceJobHandler.class);

    private final WorkflowEngine engine;

    public AdvanceJobHandler(WorkflowEngine engine) {
        this.engine = engine;
    }

    @Override
    public JobType type() {
        return JobType.ADVANCE;
    }

    @Override
    public void handle(Job job) {
        try {
            engine.advance(job.deploymentId());
        } catch (ConcurrentTransitionException e) {
            // Another actor moved the deployment first; whoever did owns the next step.
            log.info("Skipping advance for {}: {}", job.deploymentId(), e.getMessage());
        }
    }

    @Override
    public void onPermanentFailure(Job job, Exception cause) {
        engine.markFailed(job.deploymentId(), cause.toString());
    }
}
