package io.github.raulbite.zdm.batch;

import io.github.raulbite.zdm.ZdmProperties;
import io.github.raulbite.zdm.target.TargetDatabase;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.listener.ChunkListener;
import org.springframework.batch.core.listener.ItemWriteListener;
import org.springframework.batch.core.listener.StepExecutionListener;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.database.JdbcBatchItemWriter;
import org.springframework.batch.infrastructure.item.database.JdbcPagingItemReader;
import org.springframework.batch.infrastructure.item.database.Order;
import org.springframework.batch.infrastructure.item.database.builder.JdbcBatchItemWriterBuilder;
import org.springframework.batch.infrastructure.item.database.builder.JdbcPagingItemReaderBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Copies every legacy row into the new table, in id order, one chunk per transaction.
 *
 * <p>Runs during DUAL_WRITE_READ_LEGACY, so live traffic is writing both tables at the same time.
 * Two rules keep the copy from fighting the live writes:
 * <ul>
 *   <li>{@code ON CONFLICT DO NOTHING}: a row already in the target was put there by a dual-write,
 *       which is newer than anything this job could copy, so it wins.</li>
 *   <li>The reader only pages through ids. The writer re-reads each row with {@code FOR SHARE} at
 *       write time, so a concurrent delete or correction either finishes first (and we copy the
 *       result, or nothing) or waits for us (and then applies to both tables). Copying a row the
 *       reader saw a moment ago would resurrect punches deleted in between.</li>
 * </ul>
 * The job is restartable: Spring Batch remembers the last committed page.
 */
@Configuration
class BackfillJobConfig {

    @Bean
    Job backfillJob(JobRepository jobs, Step backfillStep, ClusterJobLock lock) {
        return new JobBuilder("backfillJob", jobs).listener(lock).start(backfillStep).build();
    }

    @Bean
    Step backfillStep(JobRepository jobs, PlatformTransactionManager tx,
                      JdbcPagingItemReader<Long> backfillReader,
                      JdbcBatchItemWriter<Long> backfillWriter,
                      ZdmProperties props, StopRequests stops, MeterRegistry meters) {
        return new StepBuilder("backfillStep", jobs)
                .<Long, Long>chunk(props.backfill().chunkSize())
                .transactionManager(tx)
                .reader(backfillReader)
                .writer(backfillWriter)
                .listener(new ItemWriteListener<Long>() {
                    @Override
                    public void afterWrite(Chunk<? extends Long> items) {
                        meters.counter("zdm.backfill.rows").increment(items.size());
                    }
                })
                .listener((StepExecutionListener) stops)
                .listener((ChunkListener<Long, Long>) (ChunkListener<?, ?>) stops)
                .build();
    }

    @Bean
    JdbcPagingItemReader<Long> backfillReader(DataSource dataSource, ZdmProperties props) throws Exception {
        return new JdbcPagingItemReaderBuilder<Long>()
                .name("backfillReader")
                .dataSource(dataSource)
                .selectClause("SELECT id")
                .fromClause("FROM punch_legacy")
                .sortKeys(Map.of("id", Order.ASCENDING))
                .pageSize(props.backfill().chunkSize())
                .rowMapper((rs, i) -> rs.getLong("id"))
                .build();
    }

    @Bean
    JdbcBatchItemWriter<Long> backfillWriter(DataSource dataSource, TargetDatabase target) {
        // Outbox mode: the target is another database, so instead of copying, each row becomes a
        // BACKFILL change in the outbox. The same row lock applies, and the relay keeps it in
        // order with the live writes around it.
        String sql = target.separate()
                ? "INSERT INTO punch_outbox (punch_id, op, employee_code, punched_at, site_zone, punch_type) "
                        + "SELECT l.id, 'BACKFILL', " + NormalizedSql.legacyValues("l")
                        + " FROM punch_legacy l WHERE l.id = ? FOR SHARE"
                : "INSERT INTO punch (id, employee_code, punched_at, site_zone, punch_type) "
                        + "SELECT " + NormalizedSql.legacySelect("l") + " FROM punch_legacy l WHERE l.id = ? FOR SHARE "
                        + "ON CONFLICT (id) DO NOTHING";
        return new JdbcBatchItemWriterBuilder<Long>()
                .dataSource(dataSource)
                .sql(sql)
                .itemPreparedStatementSetter((id, ps) -> ps.setLong(1, id))
                .assertUpdates(false)
                .build();
    }
}
