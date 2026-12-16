package io.github.raulbite.zdm.batch;

/** Brings one id bucket of the target back in line with legacy. */
public interface BucketRepairer {

    /** Runs inside the repair step's transaction on the application database. Returns rows changed or queued. */
    int repair(long startId, long endId);
}
