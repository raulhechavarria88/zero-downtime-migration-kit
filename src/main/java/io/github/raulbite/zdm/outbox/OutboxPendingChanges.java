package io.github.raulbite.zdm.outbox;

import io.github.raulbite.zdm.target.PendingChanges;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "zdm.target.mode", havingValue = "outbox")
class OutboxPendingChanges implements PendingChanges {

    private final OutboxRepository outbox;

    OutboxPendingChanges(OutboxRepository outbox) { this.outbox = outbox; }

    @Override
    public long backlog() {
        return outbox.backlog();
    }

    @Override
    public boolean pendingBetween(long startId, long endId) {
        return outbox.pendingBetween(startId, endId);
    }
}
