-- Fill punch_legacy with realistic-looking history before the migration starts.
-- Usage: docker compose exec -T postgres psql -U zdm -d zdm -v rows=1000000 < scripts/seed.sql
INSERT INTO punch_legacy (employee_code, punch_time, site_tz, punch_type)
SELECT 'E' || (g % 5000),
       timestamp '2025-01-01 06:00' + (g % 365) * interval '1 day' + (g % 720) * interval '1 minute',
       (ARRAY['America/New_York','America/Chicago','America/Los_Angeles','UTC'])[1 + g % 4],
       CASE WHEN g % 2 = 0 THEN 'I' ELSE 'O' END
FROM generate_series(1, :rows) g;
