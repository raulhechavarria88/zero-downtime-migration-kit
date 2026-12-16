package io.github.raulbite.zdm;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("zdm")
public record ZdmProperties(Duration phaseCacheTtl, Backfill backfill, Reconcile reconcile) {
    public record Backfill(int chunkSize) {}
    public record Reconcile(long bucketSize) {}
}
