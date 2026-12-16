package io.github.raulbite.zdm.punch;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.ZoneId;

/** Sizes mirror the column limits of both tables, so a valid request fits either shape. */
public record PunchRequest(
        @NotBlank @Size(max = 32) String employeeCode,
        @NotNull Instant punchedAt,
        @NotNull ZoneId siteZone,
        @NotNull PunchType type) {}
