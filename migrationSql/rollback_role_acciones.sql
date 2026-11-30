-- Deshace migration_role_acciones.sql: los roles vuelven a ser solo por módulo (secciones).
DO $$
BEGIN
  DROP TABLE IF EXISTS role_action_grants;
  ALTER TABLE roles DROP COLUMN IF EXISTS acciones_configuradas;
  RAISE NOTICE 'Acciones por rol borradas';
END $$;