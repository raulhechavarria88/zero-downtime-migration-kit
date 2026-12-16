package io.github.raulbite.zdm.punch;

import io.github.raulbite.zdm.phase.MigrationPhase;

/**
 * How a change reaches the new table: directly in the same transaction, or through the outbox
 * when the new table lives in another database. Called only in phases that write the target.
 */
public interface TargetWriter {

    void upsert(MigrationPhase phase, long id, PunchRequest punch);

    void delete(MigrationPhase phase, long id);

    /**
     * Corrects a punch once legacy is no longer written, as one atomic statement on the target.
     * Returns false if the punch does not exist.
     */
    boolean updateExisting(long id, PunchRequest punch);
}
