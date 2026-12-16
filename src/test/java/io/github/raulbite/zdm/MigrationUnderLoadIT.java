package io.github.raulbite.zdm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.raulbite.zdm.batch.MigrationJobs;
import io.github.raulbite.zdm.batch.ReconciliationRepository;
import io.github.raulbite.zdm.phase.IllegalPhaseChangeException;
import io.github.raulbite.zdm.phase.MigrationPhase;
import io.github.raulbite.zdm.phase.PhaseService;
import io.github.raulbite.zdm.punch.Punch;
import io.github.raulbite.zdm.punch.PunchNotFoundException;
import io.github.raulbite.zdm.punch.PunchRequest;
import io.github.raulbite.zdm.punch.PunchService;
import io.github.raulbite.zdm.punch.PunchType;
import io.github.raulbite.zdm.support.Jobs;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The whole story in one test: seed legacy data, turn on dual-write, backfill while writers
 * keep creating, correcting and deleting punches, then prove the tables match and cut over.
 */
@SpringBootTest
@Testcontainers
@TestPropertySource(properties = {"zdm.backfill.chunk-size=200", "zdm.reconcile.bucket-size=1000"})
class MigrationUnderLoadIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @Autowired PhaseService phases;
    @Autowired PunchService punches;
    @Autowired MigrationJobs jobs;
    @Autowired ReconciliationRepository reconciliation;
    @Autowired JdbcTemplate jdbc;

    static final List<ZoneId> ZONES = List.of(
            ZoneId.of("America/New_York"), ZoneId.of("America/Chicago"), ZoneId.of("UTC"));

    @Test
    void migratesUnderConcurrentWritesWithoutLosingAPunch() throws Exception {
        seedLegacy(5_000);
        assertThat(phases.current()).isEqualTo(MigrationPhase.LEGACY_ONLY);

        // Cutover gate: cannot skip ahead, and cannot read from the new table without a clean reconciliation.
        assertThatThrownBy(() -> phases.moveTo(MigrationPhase.DUAL_WRITE_READ_NEW))
                .isInstanceOf(IllegalPhaseChangeException.class);
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);
        assertThatThrownBy(() -> phases.moveTo(MigrationPhase.DUAL_WRITE_READ_NEW))
                .isInstanceOf(IllegalPhaseChangeException.class);

        // Live traffic during the backfill.
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicInteger errors = new AtomicInteger();
        ConcurrentLinkedQueue<Long> created = new ConcurrentLinkedQueue<>();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        for (int t = 0; t < 4; t++) {
            pool.submit(() -> {
                while (running.get()) {
                    try {
                        traffic(created);
                    } catch (Exception e) {
                        errors.incrementAndGet();
                    }
                }
            });
        }

        assertThat(Jobs.await(jobs, jobs.startBackfill(), Duration.ofMinutes(2)).status()).isEqualTo("COMPLETED");
        Thread.sleep(300); // a little traffic after the backfill, too
        running.set(false);
        pool.shutdown();
        assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        assertThat(errors).hasValue(0);

        ReconciliationRepository.RunSummary summary = reconcile();
        assertThat(summary.mismatchedBucketStarts()).isEmpty();
        assertThat(summary.clean()).isTrue();
        assertThat(summary.targetRows()).isEqualTo(summary.legacyRows()).isGreaterThan(5_000);

        // Cutover: reads now come from the new table and see the same data.
        Long someId = created.peek();
        Punch beforeCutover = punches.find(someId).orElseThrow();
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_NEW);
        assertThat(punches.find(someId)).contains(beforeCutover);

        phases.moveTo(MigrationPhase.NEW_ONLY);
        Punch late = punches.create(request());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM punch_legacy WHERE id = ?", Long.class, late.id()))
                .isZero();
        assertThat(punches.find(late.id())).isPresent();
    }

    private ReconciliationRepository.RunSummary reconcile() throws Exception {
        var started = jobs.startReconciliation();
        assertThat(Jobs.await(jobs, started, Duration.ofMinutes(2)).status()).isEqualTo("COMPLETED");
        long runId = jdbc.queryForObject("SELECT max(run_id) FROM reconciliation_run", Long.class);
        return reconciliation.summary(runId).orElseThrow();
    }

    private void traffic(ConcurrentLinkedQueue<Long> created) {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        int roll = r.nextInt(10);
        if (roll < 6 || created.isEmpty()) {
            created.add(punches.create(request()).id());
        } else {
            // Corrections and deletes also hit old rows the backfill has not reached yet.
            long id = r.nextBoolean() ? r.nextLong(1, 5_000) : created.peek();
            if (roll < 9) {
                try {
                    punches.correct(id, request());
                } catch (PunchNotFoundException deletedMeanwhile) {
                    // expected: another thread deleted it first
                }
            } else {
                punches.delete(id);
                created.remove(id);
            }
        }
    }

    private static PunchRequest request() {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        Instant at = Instant.parse("2026-03-01T00:00:00Z")
                .plus(r.nextLong(0, 60 * 24 * 60), ChronoUnit.MINUTES);
        return new PunchRequest("E" + r.nextInt(500), at, ZONES.get(r.nextInt(ZONES.size())),
                r.nextBoolean() ? PunchType.IN : PunchType.OUT);
    }

    private void seedLegacy(int rows) {
        // Daytime hours only: see README "DST trap" for why 01:00-02:59 local is excluded here.
        jdbc.update("""
                INSERT INTO punch_legacy (employee_code, punch_time, site_tz, punch_type)
                SELECT 'E' || (g % 500),
                       timestamp '2026-01-05 06:00' + (g % 90) * interval '1 day' + (g % 600) * interval '1 minute',
                       (ARRAY['America/New_York','America/Chicago','UTC'])[1 + g % 3],
                       CASE WHEN g % 2 = 0 THEN 'I' ELSE 'O' END
                FROM generate_series(1, ?) g
                """, rows);
    }
}
