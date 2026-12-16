-- CONTRACT: remove the old shape. The high version keeps it after every expand migration,
-- so new V-numbers in db/migration never collide with it.
-- Only runs with the "contract" profile, and
-- refuses to run unless every node has already stopped touching punch_legacy.
DO $$
BEGIN
    IF (SELECT phase FROM migration_state WHERE name = 'punch') <> 'NEW_ONLY' THEN
        RAISE EXCEPTION 'Refusing to drop punch_legacy: phase must be NEW_ONLY';
    END IF;
END $$;

DROP TABLE punch_legacy;
