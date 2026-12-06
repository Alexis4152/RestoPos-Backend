-- Ventanas de mantenimiento (traído de Demo PV). Solo SUPER_ADMIN las programa; durante una
-- ventana en curso solo el SUPER_ADMIN entra y opera. La página web pública no se afecta.
-- ddl-auto=update la crearía, pero se deja explícita. Idempotente.
DO $$
BEGIN
    CREATE TABLE IF NOT EXISTS maintenance_windows (
        id                 BIGSERIAL PRIMARY KEY,
        start_at           TIMESTAMP NOT NULL,
        end_at             TIMESTAMP NOT NULL,
        created_by_user_id BIGINT REFERENCES users(id),
        updated_by_user_id BIGINT REFERENCES users(id),
        created_at         TIMESTAMP,
        updated_at         TIMESTAMP,
        CONSTRAINT ck_maintenance_windows_rango CHECK (end_at > start_at)
    );
    CREATE INDEX IF NOT EXISTS ix_maintenance_windows_end_at ON maintenance_windows (end_at);
END
$$;
