package io.github.raulbite.zdm.phase;

import static io.github.raulbite.zdm.phase.MigrationPhase.*;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MigrationPhaseTest {

    @Test
    void movesOneStepAtATimeInEitherDirection() {
        assertThat(LEGACY_ONLY.canMoveTo(DUAL_WRITE_READ_LEGACY)).isTrue();
        assertThat(DUAL_WRITE_READ_NEW.canMoveTo(DUAL_WRITE_READ_LEGACY)).isTrue(); // rollback
        assertThat(LEGACY_ONLY.canMoveTo(DUAL_WRITE_READ_NEW)).isFalse();
        assertThat(LEGACY_ONLY.canMoveTo(LEGACY_ONLY)).isFalse();
    }

    @Test
    void neighbouringPhasesAlwaysShareAWrittenTable() {
        // This is what makes a rolling switch safe: a node one phase behind still writes
        // every table that a node one phase ahead reads from.
        MigrationPhase[] all = values();
        for (int i = 0; i + 1 < all.length; i++) {
            MigrationPhase a = all[i], b = all[i + 1];
            assertThat(writes(a, b.readsFrom())).as(a + " writes what " + b + " reads").isTrue();
            assertThat(writes(b, a.readsFrom())).as(b + " writes what " + a + " reads").isTrue();
        }
    }

    private static boolean writes(MigrationPhase p, Source s) {
        return s == Source.LEGACY ? p.writesLegacy() : p.writesTarget();
    }
}
