-- Deshace migration_login_theme.sql (quita el interruptor del tema de temporada del login).
-- Úsalo JUNTO con regresar el backend a la versión anterior: con la versión nueva y
-- ddl-auto=update, Hibernate vuelve a crear la tabla al arrancar.
DO $$
BEGIN
    DROP TABLE IF EXISTS login_theme_config;
END
$$;
