package io.github.raulbite.zdm.punch;

import java.time.Instant;
import java.time.ZoneId;

public record PunchRequest(String employeeCode, Instant punchedAt, ZoneId siteZone, PunchType type) {}
