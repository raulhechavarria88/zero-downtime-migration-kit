package io.github.raulbite.zdm.outbox;

import java.sql.Timestamp;

/**
 * One change bound for the target.
 * UPSERT overwrites (a live write or a repair), BACKFILL only inserts (a live write that got
 * there first is newer), DELETE removes the punch.
 */
record OutboxEvent(long seq, long punchId, String op, String employeeCode, Timestamp punchedAt,
                   String siteZone, String punchType) {}
