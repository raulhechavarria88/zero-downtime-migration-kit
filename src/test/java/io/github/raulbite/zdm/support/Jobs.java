package io.github.raulbite.zdm.support;

import io.github.raulbite.zdm.batch.JobView;
import io.github.raulbite.zdm.batch.MigrationJobs;
import java.time.Duration;
import java.time.Instant;

/** Waits for an asynchronous job execution to stop running. */
public final class Jobs {

    private Jobs() {}

    public static JobView await(MigrationJobs jobs, JobView started, Duration timeout) throws InterruptedException {
        Instant deadline = Instant.now().plus(timeout);
        JobView current = started;
        while (Instant.now().isBefore(deadline)) {
            current = jobs.find(started.executionId()).orElseThrow();
            if (!current.status().equals("STARTING") && !current.status().equals("STARTED")
                    && !current.status().equals("STOPPING")) {
                return current;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("job " + started.executionId() + " still " + current.status() + " after " + timeout);
    }
}
