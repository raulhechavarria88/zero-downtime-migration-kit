package io.github.raulbite.zdm.outbox;

import io.github.raulbite.zdm.phase.MigrationPhase;
import io.github.raulbite.zdm.punch.PunchRequest;
import io.github.raulbite.zdm.punch.TargetWriter;
import io.github.raulbite.zdm.target.TargetDatabase;
import java.sql.Timestamp;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * While legacy is still written, a target change becomes an outbox row in the same local
 * transaction as the legacy write, so the two can never disagree about what happened.
 * Once legacy is retired (NEW_ONLY) there is nothing to stay consistent with, and the target
 * is written directly; the phase gate guarantees the outbox is empty by then.
 */
@Component
@ConditionalOnProperty(name = "zdm.target.mode", havingValue = "outbox")
class OutboxTargetWriter implements TargetWriter {

    private final OutboxRepository outbox;
    private final TargetDatabase target;

    OutboxTargetWriter(OutboxRepository outbox, TargetDatabase target) {
        this.outbox = outbox;
        this.target = target;
    }

    @Override
    public void upsert(MigrationPhase phase, long id, PunchRequest p) {
        if (phase.writesLegacy()) {
            outbox.enqueueUpsert(id, p);
            return;
        }
        target.jdbc().update("""
                INSERT INTO punch (id, employee_code, punched_at, site_zone, punch_type)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (id) DO UPDATE SET employee_code = EXCLUDED.employee_code,
                    punched_at = EXCLUDED.punched_at, site_zone = EXCLUDED.site_zone, punch_type = EXCLUDED.punch_type
                """, id, p.employeeCode(), Timestamp.from(p.punchedAt()), p.siteZone().getId(), p.type().name());
    }

    @Override
    public void delete(MigrationPhase phase, long id) {
        if (phase.writesLegacy()) {
            outbox.enqueueDelete(id);
            return;
        }
        target.jdbc().update("DELETE FROM punch WHERE id = ?", id);
    }

    @Override
    public boolean updateExisting(long id, PunchRequest p) {
        return target.jdbc().update("""
                UPDATE punch SET employee_code = ?, punched_at = ?, site_zone = ?, punch_type = ?
                WHERE id = ?
                """, p.employeeCode(), Timestamp.from(p.punchedAt()), p.siteZone().getId(), p.type().name(), id) > 0;
    }
}
