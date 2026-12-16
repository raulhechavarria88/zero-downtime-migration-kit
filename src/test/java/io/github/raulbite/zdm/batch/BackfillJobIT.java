package io.github.raulbite.zdm.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.raulbite.zdm.phase.IllegalPhaseChangeException;
import io.github.raulbite.zdm.phase.MigrationPhase;
import io.github.raulbite.zdm.phase.PhaseService;
import io.github.raulbite.zdm.support.Jobs;
import io.github.raulbite.zdm.support.PostgresIntegrationTest;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "zdm.backfill.chunk-size=50")
class BackfillJobIT extends PostgresIntegrationTest {

    @Autowired MigrationJobs jobs;
    @Autowired PhaseService phases;

    @Test
    void refusesToRunBeforeDualWriteIsOn() {
        assertThatThrownBy(() -> jobs.startBackfill())
                .isInstanceOf(IllegalPhaseChangeException.class)
                .hasMessageContaining("DUAL_WRITE_READ_LEGACY");
    }

    @Test
    void resumesAStoppedBackfillFromItsLastCommittedChunk() throws Exception {
        seedLegacy(20_000);
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);

        JobView first = jobs.startBackfill();
        awaitRows(1_000);
        jobs.stop(first.executionId());
        JobView stopped = Jobs.await(jobs, first, Duration.ofMinutes(1));
        assertThat(stopped.status()).isEqualTo("STOPPED");
        long copiedBeforeStop = count("punch");
        assertThat(copiedBeforeStop).isBetween(1_000L, 19_999L);

        JobView resumed = Jobs.await(jobs, jobs.startBackfill(), Duration.ofMinutes(2));

        assertThat(resumed.status()).isEqualTo("COMPLETED");
        assertThat(resumed.executionId()).isNotEqualTo(first.executionId());
        // The second execution starts where the first stopped, instead of re-reading everything.
        assertThat(resumed.readCount()).isEqualTo(20_000 - stopped.writeCount());
        assertThat(count("punch")).isEqualTo(20_000);
    }

    @Test
    void doesNotOverwriteRowsAlreadyWrittenByDualWrite() throws Exception {
        seedLegacy(10);
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);
        // Simulate a target row that is newer than legacy, e.g. from a dual-write racing the copy.
        jdbc.update("INSERT INTO punch (id, employee_code, punched_at, site_zone, punch_type) "
                + "VALUES (3, 'NEWER', now(), 'UTC', 'IN')");

        Jobs.await(jobs, jobs.startBackfill(), Duration.ofMinutes(1));

        assertThat(jdbc.queryForObject("SELECT employee_code FROM punch WHERE id = 3", String.class))
                .isEqualTo("NEWER");
        assertThat(count("punch")).isEqualTo(10);
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }

    private void awaitRows(long rows) throws InterruptedException {
        for (int i = 0; i < 400 && count("punch") < rows; i++) {
            Thread.sleep(5);
        }
    }
}
