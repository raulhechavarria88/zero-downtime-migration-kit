package io.github.raulbite.zdm.target;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Where the new {@code punch} table lives. In the default same-database mode this is the
 * application's own database; in outbox mode it is a second database that only the relay,
 * the target reads and the reconciliation touch.
 *
 * @param jdbc         access to the target database
 * @param transactions transactions on the target database
 * @param separate     true when the target is not the application's own database
 */
public record TargetDatabase(JdbcTemplate jdbc, TransactionTemplate transactions, boolean separate) {}
