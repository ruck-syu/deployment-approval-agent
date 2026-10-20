package com.deployagent.job;

public interface JobHandler {

    JobType type();

    void handle(Job job);

    /** Called once when a job has used up its attempts. */
    default void onPermanentFailure(Job job, Exception cause) {
    }
}
