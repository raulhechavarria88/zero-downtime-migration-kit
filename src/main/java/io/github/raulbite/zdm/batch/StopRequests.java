package io.github.raulbite.zdm.batch;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.listener.ChunkListener;
import org.springframework.batch.core.listener.StepExecutionListener;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.stereotype.Component;

/**
 * Cooperative stop for running jobs. A stop request is checked on the job's own thread after
 * each committed chunk, which then marks the step terminate-only and the job ends STOPPED.
 *
 * <p>Stopping through {@code JobOperator.stop} from the request thread updates the same step
 * execution as the job thread and fails with an optimistic-locking error, leaving the
 * execution UNKNOWN and not restartable. Doing it here keeps one writer per execution.
 */
@Component
class StopRequests implements StepExecutionListener, ChunkListener<Object, Object> {

    private final Set<Long> requested = ConcurrentHashMap.newKeySet();
    private final ThreadLocal<StepExecution> current = new ThreadLocal<>();

    void request(long jobExecutionId) {
        requested.add(jobExecutionId);
    }

    @Override
    public void beforeStep(StepExecution stepExecution) {
        current.set(stepExecution);
    }

    @Override
    public void afterChunk(Chunk<Object> chunk) {
        StepExecution step = current.get();
        if (step != null && requested.remove(step.getJobExecutionId())) {
            step.setTerminateOnly();
        }
    }

    @Override
    public ExitStatus afterStep(StepExecution stepExecution) {
        current.remove();
        requested.remove(stepExecution.getJobExecutionId());
        return null;
    }
}
