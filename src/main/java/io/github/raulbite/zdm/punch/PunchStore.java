package io.github.raulbite.zdm.punch;

import java.util.List;
import java.util.Optional;

/** One implementation per physical table. Upserts make dual-writes safe before backfill has run. */
interface PunchStore {
    void upsert(long id, PunchRequest punch);
    void delete(long id);
    /** True if the row exists; locks it until the transaction ends so a correction cannot race a delete. */
    boolean lockIfExists(long id);
    Optional<Punch> find(long id);
    List<Punch> findByEmployee(String employeeCode, int limit);
}
