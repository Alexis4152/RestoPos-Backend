-- Tema de temporada del login (traído de Demo PV): interruptor global, solo SUPER_ADMIN (en
-- Mantenimiento), para mostrar en el login el tema del mes o el diseño sin adornos. Si la tabla
-- está vacía se considera ACTIVADO; la fila se crea la primera vez que alguien lo cambia (ver
-- LoginThemeService). ddl-auto=update la crearía, pero se deja explícita. Idempotente.
DO $$
BEGIN
    CREATE TABLE IF NOT EXISTS login_theme_config (
        id                 BIGSERIAL PRIMARY KEY,
        seasonal_enabled   BOOLEAN NOT NULL DEFAULT TRUE,
        updated_at         TIMESTAMP(6),
        updated_by_user_id BIGINT REFERENCES users(id)
    );
END
$$;
