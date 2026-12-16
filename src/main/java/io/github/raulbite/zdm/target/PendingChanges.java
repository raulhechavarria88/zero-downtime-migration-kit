package io.github.raulbite.zdm.target;

/** Changes written to legacy that have not reached the target yet. Always none in same-database mode. */
public interface PendingChanges {

    /** Number of changes waiting to be applied to the target. */
    long backlog();

    /** True if any change for a punch id in [startId, endId] is still waiting. */
    boolean pendingBetween(long startId, long endId);

    PendingChanges NONE = new PendingChanges() {
        @Override
        public long backlog() { return 0; }

        @Override
        public boolean pendingBetween(long startId, long endId) { return false; }
    };
}
