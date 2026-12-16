package io.github.raulbite.zdm.outbox;

import io.github.raulbite.zdm.target.TargetDatabase;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Applies outbox changes to the target database in seq order.
 *
 * <p>One relay runs at a time across the cluster: each batch runs in a transaction on the
 * application database that holds a transaction-scoped advisory lock, so order is total.
 * Two writes to the same punch are serialized by the legacy row lock and get their seqs in
 * commit order, which is the order that matters.
 *
 * <p>Delivery is at least once. If the target commits and the outbox delete then fails, the
 * batch is applied again: upserts are guarded by {@code source_seq}, backfill inserts and
 * deletes are naturally idempotent, so a replay converges on the same state.
 */
@Component
@ConditionalOnProperty(name = "zdm.target.mode", havingValue = "outbox")
class OutboxRelay {

    private final OutboxRepository outbox;
    private final JdbcTemplate appDb;
    private final TransactionTemplate appTransactions;
    private final TargetDatabase target;
    private final MeterRegistry meters;
    private final int batchSize;

    OutboxRelay(OutboxRepository outbox, JdbcTemplate appDb, TransactionTemplate appTransactions,
                TargetDatabase target, MeterRegistry meters, @Value("${zdm.outbox.batch-size:500}") int batchSize) {
        this.outbox = outbox;
        this.appDb = appDb;
        this.appTransactions = appTransactions;
        this.target = target;
        this.meters = meters;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${zdm.outbox.poll-interval:100ms}")
    void drain() {
        while (relayBatch() == batchSize) {
            // keep going while there is a full batch waiting
        }
    }

    /** Applies at most one batch. Returns how many changes it applied, 0 if another node holds the relay. */
    int relayBatch() {
        Integer applied = appTransactions.execute(status -> {
            Boolean leader = appDb.queryForObject("SELECT pg_try_advisory_xact_lock(hashtext('outbox-relay'))",
                    Boolean.class);
            if (!Boolean.TRUE.equals(leader)) {
                return 0;
            }
            List<OutboxEvent> events = outbox.next(batchSize);
            if (events.isEmpty()) {
                return 0;
            }
            target.transactions().executeWithoutResult(t -> apply(events));
            outbox.delete(events);
            return events.size();
        });
        meters.counter("zdm.outbox.relayed").increment(applied == null ? 0 : applied);
        return applied == null ? 0 : applied;
    }

    /** Consecutive events of the same kind go in one JDBC batch; order across kinds is kept. */
    private void apply(List<OutboxEvent> events) {
        List<OutboxEvent> run = new ArrayList<>();
        for (OutboxEvent event : events) {
            if (!run.isEmpty() && !run.getFirst().op().equals(event.op())) {
                applyRun(run);
                run.clear();
            }
            run.add(event);
        }
        applyRun(run);
    }

    private void applyRun(List<OutboxEvent> run) {
        if (run.isEmpty()) {
            return;
        }
        String sql = switch (run.getFirst().op()) {
            case "UPSERT" -> """
                    INSERT INTO punch (id, employee_code, punched_at, site_zone, punch_type, source_seq)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT (id) DO UPDATE SET employee_code = EXCLUDED.employee_code,
                        punched_at = EXCLUDED.punched_at, site_zone = EXCLUDED.site_zone,
                        punch_type = EXCLUDED.punch_type, source_seq = EXCLUDED.source_seq
                    WHERE punch.source_seq < EXCLUDED.source_seq
                    """;
            case "BACKFILL" -> """
                    INSERT INTO punch (id, employee_code, punched_at, site_zone, punch_type, source_seq)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT (id) DO NOTHING
                    """;
            case "DELETE" -> "DELETE FROM punch WHERE id = ?";
            default -> throw new IllegalStateException("unknown outbox op " + run.getFirst().op());
        };
        target.jdbc().batchUpdate(sql, run, run.size(), (PreparedStatement ps, OutboxEvent e) -> {
            ps.setLong(1, e.punchId());
            if (!e.op().equals("DELETE")) {
                ps.setString(2, e.employeeCode());
                ps.setTimestamp(3, e.punchedAt());
                ps.setString(4, e.siteZone());
                ps.setString(5, e.punchType());
                ps.setLong(6, e.seq());
            }
        });
    }
}
