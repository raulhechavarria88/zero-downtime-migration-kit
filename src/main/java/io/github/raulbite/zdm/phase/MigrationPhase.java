package io.github.raulbite.zdm.phase;

/**
 * The ordered steps of an expand/contract migration. Any two neighbouring phases are
 * safe to run side by side, which is what lets nodes switch one at a time.
 */
public enum MigrationPhase {
    /** Old code path only. The new table may exist but nobody touches it. */
    LEGACY_ONLY(true, false, Source.LEGACY),
    /** Every write goes to both tables; reads still come from legacy. Backfill and reconcile run here. */
    DUAL_WRITE_READ_LEGACY(true, true, Source.LEGACY),
    /** Cutover: reads come from the new table, writes still go to both so rollback stays cheap. */
    DUAL_WRITE_READ_NEW(true, true, Source.TARGET),
    /** Legacy is no longer written. After this the contract migration may drop it. */
    NEW_ONLY(false, true, Source.TARGET);

    public enum Source { LEGACY, TARGET }

    private final boolean writesLegacy;
    private final boolean writesTarget;
    private final Source readsFrom;

    MigrationPhase(boolean writesLegacy, boolean writesTarget, Source readsFrom) {
        this.writesLegacy = writesLegacy;
        this.writesTarget = writesTarget;
        this.readsFrom = readsFrom;
    }

    public boolean writesLegacy() { return writesLegacy; }
    public boolean writesTarget() { return writesTarget; }
    public Source readsFrom() { return readsFrom; }

    /** Only one step at a time, forwards or backwards. */
    public boolean canMoveTo(MigrationPhase next) {
        return Math.abs(next.ordinal() - ordinal()) == 1;
    }
}
