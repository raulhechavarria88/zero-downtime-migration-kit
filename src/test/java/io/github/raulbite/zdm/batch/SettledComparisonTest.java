package io.github.raulbite.zdm.batch;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SettledComparisonTest {

    static final ReconciliationRepository.BucketResult MATCH = result(true);
    static final ReconciliationRepository.BucketResult MISMATCH = result(false);

    final AtomicInteger compares = new AtomicInteger();
    final AtomicInteger sleeps = new AtomicInteger();

    @Test
    void sameDatabaseMismatchIsFinalAtOnce() throws Exception {
        var result = run(List.of(MISMATCH, MATCH), false, false);

        assertThat(result.matches()).isFalse();
        assertThat(compares).hasValue(1);
        assertThat(sleeps).hasValue(0);
    }

    @Test
    void aMatchNeedsNoSecondLook() throws Exception {
        assertThat(run(List.of(MATCH), true, true).matches()).isTrue();
        assertThat(compares).hasValue(1);
    }

    @Test
    void changeAppliedBetweenCompareAndOutboxCheckStillSettles() throws Exception {
        // The demo run hit this: the outbox was already empty, but the first compare saw the old target.
        var result = run(List.of(MISMATCH, MATCH), false, true);

        assertThat(result.matches()).isTrue();
        assertThat(compares).hasValue(2);
    }

    @Test
    void aRealMismatchIsReportedAfterTheSettleAttempts() throws Exception {
        var result = run(List.of(MISMATCH), false, true);

        assertThat(result.matches()).isFalse();
        assertThat(compares).hasValue(1 + SettledComparison.SETTLE_ATTEMPTS);
    }

    @Test
    void waitsLongerWhileChangesAreInFlightButNotForever() throws Exception {
        var result = run(List.of(MISMATCH), true, true);

        assertThat(result.matches()).isFalse();
        assertThat(compares).hasValue(1 + SettledComparison.MAX_ATTEMPTS);
    }

    private ReconciliationRepository.BucketResult run(List<ReconciliationRepository.BucketResult> answers,
                                                      boolean inFlight, boolean targetTrails) throws Exception {
        Iterator<ReconciliationRepository.BucketResult> it = answers.iterator();
        ReconciliationRepository.BucketResult[] last = {null};
        return SettledComparison.compare(() -> {
            compares.incrementAndGet();
            if (it.hasNext()) {
                last[0] = it.next();
            }
            return last[0];
        }, () -> inFlight, targetTrails, sleeps::incrementAndGet);
    }

    private static ReconciliationRepository.BucketResult result(boolean matches) {
        return new ReconciliationRepository.BucketResult(1, 0, 999, 10, 10, "a", matches ? "a" : "b", matches);
    }
}
