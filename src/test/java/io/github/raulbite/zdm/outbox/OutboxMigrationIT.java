package io.github.raulbite.zdm.outbox;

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
import io.github.raulbite.zdm.support.OutboxIntegrationTest;
import java.sql.Connection;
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
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;

/** The full migration with the new table in another database, under concurrent writes. */
class OutboxMigrationIT extends OutboxIntegrationTest {

    @Autowired PhaseService phases;
    @Autowired PunchService punches;
    @Autowired MigrationJobs jobs;
    @Autowired ReconciliationRepository reconciliation;
    @Autowired DataSource dataSource;

    static final List<ZoneId> ZONES = List.of(
            ZoneId.of("America/New_York"), ZoneId.of("America/Chicago"), ZoneId.of("UTC"));

    @Test
    void migratesAcrossDatabasesUnderConcurrentWrites() throws Exception {
        seedLegacy(5_000);
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);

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
        // Reconcile while writers are still going: buckets with changes in flight are re-checked.
        ReconciliationRepository.RunSummary duringLoad = reconcile();
        running.set(false);
        pool.shutdown();
        assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        assertThat(errors).hasValue(0);
        assertThat(duringLoad.status()).isEqualTo("COMPLETED");

        awaitOutboxDrained(Duration.ofSeconds(30));
        ReconciliationRepository.RunSummary summary = reconcile();
        assertThat(summary.mismatchedBucketStarts()).isEmpty();
        assertThat(summary.targetRows()).isEqualTo(summary.legacyRows());
        assertThat(targetCount()).isEqualTo(summary.legacyRows());

        Long someId = created.peek();
        Punch beforeCutover = punches.find(someId).orElseThrow();
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_NEW);
        assertThat(punches.find(someId)).contains(beforeCutover);

        phases.moveTo(MigrationPhase.NEW_ONLY);
        Punch late = punches.create(request());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM punch_outbox", Long.class)).isZero();
        assertThat(late.id()).isPositive();
        assertThat(punches.find(late.id())).contains(late);
        Punch corrected = punches.correct(late.id(), request());
        assertThat(punches.find(late.id())).contains(corrected);
    }

    @Test
    void newOnlyWaitsUntilTheOutboxIsEmpty() throws Exception {
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);
        jdbc.update("INSERT INTO reconciliation_run (run_id, status, finished_at) VALUES (1, 'COMPLETED', now())");
        jdbc.update("INSERT INTO reconciliation_result (run_id, bucket_start, bucket_end, legacy_count, target_count, "
                + "matches) VALUES (1, 0, 999, 0, 0, true)");
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_NEW);

        try (Connection relayHolder = dataSource.getConnection()) {
            // Hold the relay's lock, as a relay on another node would while it works.
            relayHolder.createStatement().execute("SELECT pg_advisory_lock(hashtext('outbox-relay'))");
            punches.create(request());

            assertThatThrownBy(() -> phases.moveTo(MigrationPhase.NEW_ONLY))
                    .isInstanceOf(IllegalPhaseChangeException.class)
                    .hasMessageContaining("1 changes still on their way to the target after");

            relayHolder.createStatement().execute("SELECT pg_advisory_unlock(hashtext('outbox-relay'))");
        }
        awaitOutboxDrained(Duration.ofSeconds(10));

        assertThat(phases.moveTo(MigrationPhase.NEW_ONLY)).isEqualTo(MigrationPhase.NEW_ONLY);
    }

    @Test
    void switchesToNewOnlyWhileWritesKeepComing() throws Exception {
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);
        jdbc.update("INSERT INTO reconciliation_run (run_id, status, finished_at) VALUES (1, 'COMPLETED', now())");
        jdbc.update("INSERT INTO reconciliation_result (run_id, bucket_start, bucket_end, legacy_count, target_count, "
                + "matches) VALUES (1, 0, 999, 0, 0, true)");
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_NEW);

        AtomicBoolean running = new AtomicBoolean(true);
        AtomicInteger errors = new AtomicInteger();
        ConcurrentLinkedQueue<Long> created = new ConcurrentLinkedQueue<>();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        for (int t = 0; t < 4; t++) {
            pool.submit(() -> {
                while (running.get()) {
                    try {
                        created.add(punches.create(request()).id());
                    } catch (Exception e) {
                        errors.incrementAndGet();
                    }
                }
            });
        }
        Thread.sleep(300);

        assertThat(phases.moveTo(MigrationPhase.NEW_ONLY)).isEqualTo(MigrationPhase.NEW_ONLY);
        Thread.sleep(300);
        running.set(false);
        pool.shutdown();
        assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();

        assertThat(errors).hasValue(0);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM punch_outbox", Long.class)).isZero();
        // Every punch, written before or after the switch, is in the target exactly once.
        assertThat(targetCount()).isEqualTo(created.size());
    }

    @Test
    void replayingAlreadyAppliedChangesDoesNotRollBackNewerOnes() throws Exception {
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);
        Punch original = punches.create(new PunchRequest("BEFORE", Instant.parse("2026-10-20T12:00:00Z"),
                ZoneId.of("UTC"), PunchType.IN));
        Punch corrected = punches.correct(original.id(), new PunchRequest("AFTER", original.punchedAt(),
                ZoneId.of("UTC"), PunchType.IN));
        awaitOutboxDrained(Duration.ofSeconds(10));
        long appliedSeq = target.jdbc().queryForObject("SELECT source_seq FROM punch WHERE id = ?", Long.class,
                original.id());

        // As if the relay applied a batch but crashed before deleting it: the older change comes again.
        jdbc.update("INSERT INTO punch_outbox (seq, punch_id, op, employee_code, punched_at, site_zone, punch_type) "
                        + "VALUES (?, ?, 'UPSERT', ?, ?, ?, ?)",
                appliedSeq - 1, original.id(), original.employeeCode(), java.sql.Timestamp.from(original.punchedAt()),
                original.siteZone().getId(), original.type().name());
        awaitOutboxDrained(Duration.ofSeconds(10));

        assertThat(target.jdbc().queryForObject("SELECT source_seq FROM punch WHERE id = ?", Long.class,
                original.id())).isEqualTo(appliedSeq);
        assertThat(target.jdbc().queryForObject("SELECT employee_code FROM punch WHERE id = ?", String.class,
                original.id())).isEqualTo(corrected.employeeCode());
    }

    private ReconciliationRepository.RunSummary reconcile() throws Exception {
        assertThat(Jobs.await(jobs, jobs.startReconciliation(), Duration.ofMinutes(2)).status()).isEqualTo("COMPLETED");
        long runId = jdbc.queryForObject("SELECT max(run_id) FROM reconciliation_run", Long.class);
        return reconciliation.summary(runId).orElseThrow();
    }

    private void traffic(ConcurrentLinkedQueue<Long> created) {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        int roll = r.nextInt(10);
        if (roll < 6 || created.isEmpty()) {
            created.add(punches.create(request()).id());
        } else {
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
        Instant at = Instant.parse("2026-10-20T00:00:00Z").plus(r.nextLong(0, 30 * 24 * 60), ChronoUnit.MINUTES);
        return new PunchRequest("E" + r.nextInt(500), at, ZONES.get(r.nextInt(ZONES.size())),
                r.nextBoolean() ? PunchType.IN : PunchType.OUT);
    }
}
