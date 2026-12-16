package io.github.raulbite.zdm.phase;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raulbite.zdm.support.PostgresIntegrationTest;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

class PhaseLockingIT extends PostgresIntegrationTest {

    @Autowired PhaseService phases;
    @Autowired TransactionTemplate tx;

    @Test
    void phaseChangeWaitsForAWriteThatAlreadyReadThePhase() throws Exception {
        CountDownLatch phaseRead = new CountDownLatch(1);
        CountDownLatch finishWrite = new CountDownLatch(1);

        CompletableFuture<MigrationPhase> write = CompletableFuture.supplyAsync(() -> tx.execute(status -> {
            MigrationPhase seen = phases.currentForWrite();
            phaseRead.countDown();
            await(finishWrite);
            return seen;
        }));
        assertThat(phaseRead.await(5, TimeUnit.SECONDS)).isTrue();

        CompletableFuture<MigrationPhase> change =
                CompletableFuture.supplyAsync(() -> phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY));
        Thread.sleep(300);
        assertThat(change).as("phase change must wait for the in-flight write").isNotDone();

        finishWrite.countDown();
        assertThat(write.get(5, TimeUnit.SECONDS)).isEqualTo(MigrationPhase.LEGACY_ONLY);
        assertThat(change.get(5, TimeUnit.SECONDS)).isEqualTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);
    }

    @Test
    void writesStartedAfterAPhaseChangeSeeTheNewPhase() {
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);

        MigrationPhase seen = tx.execute(status -> phases.currentForWrite());
        assertThat(seen).isEqualTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
