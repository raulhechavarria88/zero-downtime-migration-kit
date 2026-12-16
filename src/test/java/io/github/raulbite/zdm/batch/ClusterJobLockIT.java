package io.github.raulbite.zdm.batch;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raulbite.zdm.phase.MigrationPhase;
import io.github.raulbite.zdm.phase.PhaseService;
import io.github.raulbite.zdm.support.Jobs;
import io.github.raulbite.zdm.support.PostgresIntegrationTest;
import java.sql.Connection;
import java.time.Duration;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class ClusterJobLockIT extends PostgresIntegrationTest {

    @Autowired MigrationJobs jobs;
    @Autowired PhaseService phases;
    @Autowired DataSource dataSource;

    @Test
    void aJobDoesNotRunWhileAnotherNodeHoldsItsLock() throws Exception {
        seedLegacy(100);
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);

        try (Connection otherNode = dataSource.getConnection()) {
            otherNode.createStatement().execute("SELECT pg_advisory_lock(hashtext('backfillJob'))");

            JobView blocked = Jobs.await(jobs, jobs.startBackfill(), Duration.ofSeconds(30));

            assertThat(blocked.status()).isEqualTo("FAILED");
            assertThat(blocked.exitDescription()).contains("already running on another node");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM punch", Long.class)).isZero();

            // Releasing explicitly matters: a pooled connection keeps session locks after close().
            otherNode.createStatement().execute("SELECT pg_advisory_unlock(hashtext('backfillJob'))");
        }

        // The other node finished, so the next start goes through.
        JobView resumed = Jobs.await(jobs, jobs.startBackfill(), Duration.ofSeconds(30));
        assertThat(resumed.status()).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM punch", Long.class)).isEqualTo(100);
    }
}
