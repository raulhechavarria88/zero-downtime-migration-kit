package io.github.raulbite.zdm.batch;

import org.springframework.boot.batch.autoconfigure.BatchTaskExecutor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
class JobsConfig {

    /**
     * Jobs run on their own threads so the admin API answers at once with an execution id.
     * A backfill of millions of rows would otherwise hold an HTTP request open for minutes.
     */
    @Bean
    @BatchTaskExecutor
    TaskExecutor migrationJobExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("migration-job-");
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(0);
        executor.initialize();
        return executor;
    }
}
