-- Deshace migration_clientes_sugeridos.sql (borra el directorio de clientes; los pedidos se
-- quedan, solo sin la liga a su ficha).
DO $$
BEGIN
  ALTER TABLE ordenes DROP CONSTRAINT IF EXISTS fk_ordenes_cliente_directorio;
  DROP INDEX IF EXISTS ix_ordenes_cliente_directorio;
  ALTER TABLE ordenes DROP COLUMN IF EXISTS cliente_directorio_id;
  DROP TABLE IF EXISTS clientes_directorio;
  DROP INDEX IF EXISTS ix_ordenes_cliente_pos;
  RAISE NOTICE 'Directorio de clientes borrado';
END $$;
