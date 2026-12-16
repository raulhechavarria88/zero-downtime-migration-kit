package io.github.raulbite.zdm.target;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Default mode: both tables in one database, dual-write in one local transaction. */
@Configuration
@ConditionalOnProperty(name = "zdm.target.mode", havingValue = "same-database", matchIfMissing = true)
class SameDatabaseTargetConfig {

    @Bean
    TargetDatabase targetDatabase(JdbcTemplate jdbc, TransactionTemplate transactions) {
        return new TargetDatabase(jdbc, transactions, false);
    }

    /** Dual-writes commit to both tables at once, so nothing is ever in flight. */
    @Bean
    PendingChanges pendingChanges() {
        return PendingChanges.NONE;
    }
}
