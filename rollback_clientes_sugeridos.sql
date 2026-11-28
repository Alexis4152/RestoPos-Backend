-- Deshace migration_clientes_sugeridos.sql.
DO $$
BEGIN
  DROP INDEX IF EXISTS ix_ordenes_cliente_pos;
  RAISE NOTICE 'Índice de clientes sugeridos borrado';
END $$;
