package com.deployagent.approval;

import com.deployagent.job.Job;
import com.deployagent.job.JobHandler;
import com.deployagent.job.JobType;
import org.springframework.stereotype.Component;

@Component
public class ApprovalTimeoutJobHandler implements JobHandler {

    private final ApprovalService approvals;

    public ApprovalTimeoutJobHandler(ApprovalService approvals) {
        this.approvals = approvals;
    }

    @Override
    public JobType type() {
        return JobType.APPROVAL_TIMEOUT;
    }

    @Override
    public void handle(Job job) {
        approvals.onTimeout(job.payload().get("taskId").asLong());
    }
}
