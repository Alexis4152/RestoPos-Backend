-- =====================================================================
--  Migración: índice para autocompletar clientes al capturar pedidos
--
--  Busca por tienda y fecha los pedidos con datos de cliente (nombre / teléfono).
--  PostgreSQL. UNA SOLA SENTENCIA (bloque DO), se puede correr más de una vez.
--  Deshacer: rollback_clientes_sugeridos.sql
-- =====================================================================
DO $$
BEGIN
  CREATE INDEX IF NOT EXISTS ix_ordenes_cliente_pos ON ordenes (tienda_id, opened_at DESC)
    WHERE cliente_nombre IS NOT NULL;
  RAISE NOTICE 'Índice de clientes sugeridos listo';
END $$;
