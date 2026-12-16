package io.github.raulbite.zdm.punch;

import io.github.raulbite.zdm.phase.MigrationPhase;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Writes the new table directly, inside the caller's transaction on the shared database. */
@Component
@ConditionalOnProperty(name = "zdm.target.mode", havingValue = "same-database", matchIfMissing = true)
class SameDatabaseTargetWriter implements TargetWriter {

    private final TargetPunchStore target;

    SameDatabaseTargetWriter(TargetPunchStore target) { this.target = target; }

    @Override
    public void upsert(MigrationPhase phase, long id, PunchRequest punch) {
        target.upsert(id, punch);
    }

    @Override
    public void delete(MigrationPhase phase, long id) {
        target.delete(id);
    }

    @Override
    public boolean updateExisting(long id, PunchRequest punch) {
        return target.updateIfExists(id, punch);
    }
}
