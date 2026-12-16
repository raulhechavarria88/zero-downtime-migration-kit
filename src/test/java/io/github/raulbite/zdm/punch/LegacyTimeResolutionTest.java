package io.github.raulbite.zdm.punch;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class LegacyTimeResolutionTest {

    static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    @Test
    void repeatedAutumnHourResolvesToStandardTimeLikePostgres() {
        assertThat(LegacyPunchStore.toInstant(LocalDateTime.parse("2026-11-01T01:30"), NEW_YORK))
                .isEqualTo(Instant.parse("2026-11-01T06:30:00Z"));
    }

    @Test
    void skippedSpringHourMovesForwardLikePostgres() {
        assertThat(LegacyPunchStore.toInstant(LocalDateTime.parse("2026-03-08T02:30"), NEW_YORK))
                .isEqualTo(Instant.parse("2026-03-08T07:30:00Z"));
    }

    @Test
    void ordinaryTimesAreUnambiguous() {
        assertThat(LegacyPunchStore.toInstant(LocalDateTime.parse("2026-07-01T09:00"), NEW_YORK))
                .isEqualTo(Instant.parse("2026-07-01T13:00:00Z"));
    }
}
