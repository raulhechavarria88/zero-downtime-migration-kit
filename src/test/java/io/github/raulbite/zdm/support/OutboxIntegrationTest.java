package io.github.raulbite.zdm.support;

import io.github.raulbite.zdm.target.TargetDatabase;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * Outbox mode: legacy and the outbox in the application database, the new table in a second
 * database (zdm_target) on the same PostgreSQL server.
 */
@TestPropertySource(properties = {"zdm.target.mode=outbox", "zdm.outbox.poll-interval=20ms"})
public abstract class OutboxIntegrationTest extends PostgresIntegrationTest {

    static {
        try {
            POSTGRES.execInContainer("psql", "-U", POSTGRES.getUsername(), "-d", POSTGRES.getDatabaseName(),
                    "-c", "CREATE DATABASE zdm_target");
        } catch (Exception e) {
            throw new IllegalStateException("could not create the target database", e);
        }
    }

    @DynamicPropertySource
    static void targetDatabase(DynamicPropertyRegistry registry) {
        registry.add("zdm.target.datasource.url",
                () -> POSTGRES.getJdbcUrl().replace("/" + POSTGRES.getDatabaseName(), "/zdm_target"));
        registry.add("zdm.target.datasource.username", POSTGRES::getUsername);
        registry.add("zdm.target.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    protected TargetDatabase target;

    @BeforeEach
    void resetTarget() {
        jdbc.execute("TRUNCATE punch_outbox");
        target.jdbc().execute("TRUNCATE punch");
    }

    /** Waits until the relay has applied everything in the outbox. */
    protected void awaitOutboxDrained(Duration timeout) throws InterruptedException {
        Instant deadline = Instant.now().plus(timeout);
        while (jdbc.queryForObject("SELECT count(*) FROM punch_outbox", Long.class) > 0) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("outbox not drained after " + timeout);
            }
            Thread.sleep(20);
        }
    }

    protected long targetCount() {
        return target.jdbc().queryForObject("SELECT count(*) FROM punch", Long.class);
    }
}
