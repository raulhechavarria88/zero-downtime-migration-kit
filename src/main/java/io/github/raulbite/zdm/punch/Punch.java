package io.github.raulbite.zdm.punch;

import java.time.Instant;
import java.time.ZoneId;

/** The one shape the API speaks, whichever table it was read from. */
public record Punch(long id, String employeeCode, Instant punchedAt, ZoneId siteZone, PunchType type) {}
