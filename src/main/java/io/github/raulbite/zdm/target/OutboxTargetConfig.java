package io.github.raulbite.zdm.target;

import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Outbox mode: the new table lives in a second database.
 *
 * <p>The target pool is deliberately not a {@code DataSource} bean. Spring Boot only
 * auto-configures the application's own DataSource when none exists, and Batch, Flyway and
 * the default transaction manager must all stay on that one.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "zdm.target.mode", havingValue = "outbox")
@EnableConfigurationProperties(OutboxTargetConfig.TargetDataSourceProperties.class)
class OutboxTargetConfig {

    @ConfigurationProperties("zdm.target.datasource")
    record TargetDataSourceProperties(String url, String username, String password, Integer maximumPoolSize) {}

    /** Owns the target pool so it is closed with the application context. */
    static final class TargetPool implements DisposableBean {
        final HikariDataSource dataSource = new HikariDataSource();

        @Override
        public void destroy() {
            dataSource.close();
        }
    }

    @Bean
    TargetPool targetPool(TargetDataSourceProperties props) {
        TargetPool pool = new TargetPool();
        pool.dataSource.setPoolName("target");
        pool.dataSource.setJdbcUrl(props.url());
        pool.dataSource.setUsername(props.username());
        pool.dataSource.setPassword(props.password());
        pool.dataSource.setMaximumPoolSize(props.maximumPoolSize() == null ? 10 : props.maximumPoolSize());
        return pool;
    }

    @Bean
    TargetDatabase targetDatabase(TargetPool pool) {
        Flyway.configure()
                .dataSource(pool.dataSource)
                .locations("classpath:db/target")
                .load()
                .migrate();
        return new TargetDatabase(new JdbcTemplate(pool.dataSource),
                new TransactionTemplate(new DataSourceTransactionManager(pool.dataSource)), true);
    }
}
