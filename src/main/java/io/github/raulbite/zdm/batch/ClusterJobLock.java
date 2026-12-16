package io.github.raulbite.zdm.batch;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.listener.JobExecutionListener;
import org.springframework.stereotype.Component;

/**
 * Makes sure only one node in the cluster runs a given migration job at a time. Each job holds
 * a Postgres session advisory lock, keyed by job name, on a connection of its own for as long
 * as it runs. If the node dies, Postgres drops the session and the lock with it. Pooled
 * connections outlive their borrower, so the lock is always released explicitly.
 *
 * <p>The admin API already refuses to start a job that the job repository shows as running;
 * this closes the gap when two nodes receive a start request at the same moment.
 */
@Component
class ClusterJobLock implements JobExecutionListener {

    private final DataSource dataSource;
    private final Map<Long, Connection> held = new ConcurrentHashMap<>();

    ClusterJobLock(DataSource dataSource) { this.dataSource = dataSource; }

    @Override
    public void beforeJob(JobExecution execution) {
        String job = execution.getJobInstance().getJobName();
        try {
            Connection connection = dataSource.getConnection();
            connection.setAutoCommit(true);
            if (!tryLock(connection, job)) {
                connection.close();
                throw new JobConflictException(job + " is already running on another node");
            }
            held.put(execution.getId(), connection);
        } catch (SQLException e) {
            throw new IllegalStateException("could not take the cluster lock for " + job, e);
        }
    }

    @Override
    public void afterJob(JobExecution execution) {
        Connection connection = held.remove(execution.getId());
        if (connection == null) {
            return;
        }
        try (connection; PreparedStatement unlock =
                connection.prepareStatement("SELECT pg_advisory_unlock(hashtext(?))")) {
            unlock.setString(1, execution.getJobInstance().getJobName());
            unlock.execute();
        } catch (SQLException e) {
            // The connection goes back to the pool on close and would keep the lock with it,
            // so drop it instead: ending the session is what releases a session lock.
            abort(connection);
        }
    }

    private static void abort(Connection connection) {
        try {
            connection.abort(Runnable::run);
        } catch (SQLException ignored) {
            // nothing more we can do; the pool will retire the broken connection
        }
    }

    private static boolean tryLock(Connection connection, String job) throws SQLException {
        try (PreparedStatement lock = connection.prepareStatement("SELECT pg_try_advisory_lock(hashtext(?))")) {
            lock.setString(1, job);
            try (ResultSet rs = lock.executeQuery()) {
                rs.next();
                return rs.getBoolean(1);
            }
        }
    }
}
