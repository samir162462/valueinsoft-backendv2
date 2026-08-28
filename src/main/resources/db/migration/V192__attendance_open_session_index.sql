-- ============================================================
-- V192: Attendance open-session lookup index
--
-- The 18-hour session ceiling introduces two hot lookups over
-- hr_attendance_day that both filter on "still open":
--   * getOpenAttendanceDayByUser  - branch_id, user_id, clock_out IS NULL
--   * getExpiredOpenAttendanceDays - clock_out IS NULL, clock_in < cutoff
--
-- Existing indexes are keyed on (attendance_date, branch_id), which does not
-- serve either predicate. A partial index keeps this tiny: only sessions that
-- are currently open are indexed, so it stays near-empty in normal operation.
-- ============================================================

DO $$
DECLARE
    tenant_schema TEXT;
BEGIN
    FOR tenant_schema IN
        SELECT schema_name
        FROM information_schema.schemata
        WHERE schema_name ~ '^c_[0-9]+$'
        ORDER BY schema_name
    LOOP
        IF to_regclass(format('%I.hr_attendance_day', tenant_schema)) IS NULL THEN
            CONTINUE;
        END IF;

        EXECUTE format(
            'CREATE INDEX IF NOT EXISTS idx_hr_attendance_day_open_session
                 ON %I.hr_attendance_day (clock_in)
                 WHERE clock_out IS NULL AND clock_in IS NOT NULL',
            tenant_schema);

        EXECUTE format(
            'CREATE INDEX IF NOT EXISTS idx_hr_attendance_day_open_user
                 ON %I.hr_attendance_day (branch_id, user_id, attendance_date DESC)
                 WHERE clock_out IS NULL AND clock_in IS NOT NULL',
            tenant_schema);
    END LOOP;
END $$;
