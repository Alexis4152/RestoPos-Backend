-- Deshace migration_costos_envio.sql: vuelve el costo de envío único (tienda_info.costo_envio_domicilio,
-- que la app mantuvo igual al predeterminado, así que no se pierde).
DO $$
BEGIN
  DROP TABLE IF EXISTS costos_envio;
  ALTER TABLE ordenes DROP COLUMN IF EXISTS costo_envio_id;
  RAISE NOTICE 'Costos de envío borrados';
END $$;
