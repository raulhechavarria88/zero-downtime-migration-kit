package io.github.raulbite.zdm.phase;

import io.github.raulbite.zdm.ZdmProperties;
import io.github.raulbite.zdm.batch.ReconciliationRepository;
import io.github.raulbite.zdm.target.PendingChanges;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PhaseService {

    private static final String NAME = "punch";

    private final JdbcTemplate jdbc;
    private final ReconciliationRepository reconciliation;
    private final PendingChanges pending;
    private final Duration drainTimeout;
    private final ZdmProperties props;
    private final Clock clock = Clock.systemUTC();

    private volatile MigrationPhase cached;
    private volatile Instant cachedAt = Instant.EPOCH;

    public PhaseService(JdbcTemplate jdbc, ReconciliationRepository reconciliation, PendingChanges pending,
                        ZdmProperties props, @Value("${zdm.outbox.drain-timeout:2s}") Duration drainTimeout) {
        this.jdbc = jdbc;
        this.reconciliation = reconciliation;
        this.pending = pending;
        this.drainTimeout = drainTimeout;
        this.props = props;
    }

    /** For reads. May be up to phase-cache-ttl stale, which is fine because neighbouring phases agree. */
    public MigrationPhase current() {
        if (cached == null || cachedAt.plus(props.phaseCacheTtl()).isBefore(clock.instant())) {
            cached = load("");
            cachedAt = clock.instant();
        }
        return cached;
    }

    /**
     * For writes. Must be called inside the write transaction: the shared lock means a
     * phase change cannot commit while this write is still in flight.
     */
    public MigrationPhase currentForWrite() {
        return load(" FOR SHARE");
    }

    @Transactional
    public MigrationPhase moveTo(MigrationPhase next) {
        MigrationPhase now = load(" FOR UPDATE");
        if (!now.canMoveTo(next)) {
            throw new IllegalPhaseChangeException(now + " -> " + next + " skips a step");
        }
        if (next == MigrationPhase.DUAL_WRITE_READ_NEW && now == MigrationPhase.DUAL_WRITE_READ_LEGACY
                && !reconciliation.latestRunIsClean()) {
            throw new IllegalPhaseChangeException("cutover blocked: latest reconciliation run is missing or has mismatches");
        }
        if (next == MigrationPhase.NEW_ONLY) {
            awaitEmptyOutbox();
        }
        jdbc.update("UPDATE migration_state SET phase = ?, changed_at = now() WHERE name = ?", next.name(), NAME);
        cached = next;
        cachedAt = clock.instant();
        return next;
    }

    /**
     * NEW_ONLY writes the target directly, so a change still in the outbox would land after newer
     * direct writes. Under live load the outbox is never empty at any given instant, but while
     * this transaction holds the phase row FOR UPDATE no new change can be queued: writers wait
     * on their FOR SHARE read. So the relay drains what is left, and writes pause only that long.
     */
    private void awaitEmptyOutbox() {
        Instant deadline = clock.instant().plus(drainTimeout);
        long backlog;
        while ((backlog = pending.backlog()) > 0) {
            if (clock.instant().isAfter(deadline)) {
                throw new IllegalPhaseChangeException("NEW_ONLY blocked: " + backlog
                        + " changes still on their way to the target after " + drainTimeout.toMillis() + " ms");
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalPhaseChangeException("NEW_ONLY interrupted while the outbox drained");
            }
        }
    }

    private MigrationPhase load(String lockClause) {
        String phase = jdbc.queryForObject(
                "SELECT phase FROM migration_state WHERE name = ?" + lockClause, String.class, NAME);
        return MigrationPhase.valueOf(phase);
    }
}
