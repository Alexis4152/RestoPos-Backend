-- Roles y permisos por acción: cada rol guarda qué acciones puede hacer dentro de sus módulos
-- ("MODULO:ACCION", ver Acciones.java). La app crea las tablas sola (ddl-auto) y, al arrancar,
-- le pone a cada rol sus acciones iniciales una sola vez (RoleService#configurarAccionesIniciales):
--   ADMIN todas; CAJERO, MESERO y REPARTIDOR lo que ya hacían. Este script solo deja lista la
-- estructura por si se corre antes de levantar la app.
-- Deshacer: rollback_role_acciones.sql
DO $$
BEGIN
  CREATE TABLE IF NOT EXISTS role_action_grants (
    role_id bigint NOT NULL REFERENCES roles(id),
    accion  varchar(60) NOT NULL
  );
  CREATE INDEX IF NOT EXISTS ix_role_action_grants_role ON role_action_grants (role_id);
  ALTER TABLE roles ADD COLUMN IF NOT EXISTS acciones_configuradas boolean NOT NULL DEFAULT false;
  RAISE NOTICE 'Acciones por rol listas (la app las llena al arrancar)';
END $$;