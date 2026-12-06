-- Deshace migration_maintenance.sql (borra el historial de ventanas).
DO $$
BEGIN
    DROP TABLE IF EXISTS maintenance_windows;
END
$$;
