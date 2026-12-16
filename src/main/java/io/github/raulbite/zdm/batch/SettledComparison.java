package io.github.raulbite.zdm.batch;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Decides when a bucket mismatch is real. In outbox mode the target trails legacy by the relay
 * delay, so a bucket can differ only because a change is on its way. Checking the outbox after
 * the compare is not enough: the change can be applied, and leave the outbox, between the two.
 *
 * <p>So a mismatching bucket is compared again: always a few times (covering one relay round
 * trip), and for longer while the outbox still holds a change for it. In same-database mode
 * nothing is ever in flight and the first answer is final.
 */
final class SettledComparison {

    static final int SETTLE_ATTEMPTS = 3;
    static final int MAX_ATTEMPTS = 25;

    interface Sleeper {
        void sleep() throws InterruptedException;
    }

    private SettledComparison() {}

    static ReconciliationRepository.BucketResult compare(Supplier<ReconciliationRepository.BucketResult> compare,
                                                         BooleanSupplier inFlight, boolean targetTrails,
                                                         Sleeper sleeper) throws InterruptedException {
        ReconciliationRepository.BucketResult result = compare.get();
        if (!targetTrails) {
            return result;
        }
        for (int attempt = 0; !result.matches() && attempt < MAX_ATTEMPTS; attempt++) {
            if (attempt >= SETTLE_ATTEMPTS && !inFlight.getAsBoolean()) {
                break;
            }
            sleeper.sleep();
            result = compare.get();
        }
        return result;
    }
}
