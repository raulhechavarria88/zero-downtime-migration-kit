package io.github.raulbite.zdm.punch;

import io.micrometer.core.instrument.MeterRegistry;
import io.github.raulbite.zdm.phase.MigrationPhase;
import io.github.raulbite.zdm.phase.PhaseService;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Routes every read and write according to the current migration phase. Both tables live in
 * the same database, so a dual-write is one local transaction: either both rows change or neither.
 */
@Service
public class PunchService {

    private final PhaseService phases;
    private final LegacyPunchStore legacy;
    private final TargetPunchStore target;
    private final TargetWriter targetWriter;
    private final JdbcTemplate jdbc;
    private final MeterRegistry meters;

    PunchService(PhaseService phases, LegacyPunchStore legacy, TargetPunchStore target, TargetWriter targetWriter,
                 JdbcTemplate jdbc, MeterRegistry meters) {
        this.phases = phases;
        this.legacy = legacy;
        this.target = target;
        this.targetWriter = targetWriter;
        this.jdbc = jdbc;
        this.meters = meters;
    }

    @Transactional
    public Punch create(PunchRequest request) {
        long id = jdbc.queryForObject("SELECT nextval('punch_id_seq')", Long.class);
        write(phases.currentForWrite(), id, request);
        return new Punch(id, request.employeeCode(), request.punchedAt(), request.siteZone(), request.type());
    }

    /**
     * Corrections only apply to punches that exist. The row is checked in the table that is
     * complete in the current phase: legacy until it stops being written, then the new table.
     */
    @Transactional
    public Punch correct(long id, PunchRequest request) {
        MigrationPhase phase = phases.currentForWrite();
        if (phase.writesLegacy()) {
            if (!legacy.lockIfExists(id)) {
                throw new PunchNotFoundException(id);
            }
            write(phase, id, request);
        } else {
            if (!targetWriter.updateExisting(id, request)) {
                throw new PunchNotFoundException(id);
            }
            meters.counter("zdm.punch.writes", "op", "upsert", "phase", phase.name()).increment();
        }
        return new Punch(id, request.employeeCode(), request.punchedAt(), request.siteZone(), request.type());
    }

    @Transactional
    public void delete(long id) {
        MigrationPhase phase = phases.currentForWrite();
        if (phase.writesLegacy()) legacy.delete(id);
        if (phase.writesTarget()) targetWriter.delete(phase, id);
        meters.counter("zdm.punch.writes", "op", "delete", "phase", phase.name()).increment();
    }

    @Transactional(readOnly = true)
    public Optional<Punch> find(long id) {
        return reader().find(id);
    }

    @Transactional(readOnly = true)
    public List<Punch> findByEmployee(String employeeCode, int limit) {
        return reader().findByEmployee(employeeCode, limit);
    }

    private void write(MigrationPhase phase, long id, PunchRequest request) {
        if (phase.writesLegacy()) legacy.upsert(id, request);
        if (phase.writesTarget()) targetWriter.upsert(phase, id, request);
        meters.counter("zdm.punch.writes", "op", "upsert", "phase", phase.name()).increment();
    }

    private PunchStore reader() {
        return phases.current().readsFrom() == MigrationPhase.Source.LEGACY ? legacy : target;
    }
}
