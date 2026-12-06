-- Deshace migration_folios_tienda.sql. Ojo: las ventas y órdenes hechas después de la migración
-- tienen folios por tienda que pueden repetirse entre tiendas; al volver al id general ya no se
-- generan así, pero esos folios ya impresos se quedan como están.
DO $$
BEGIN
  DROP INDEX IF EXISTS ux_ordenes_tienda_numero;
  ALTER TABLE ordenes DROP COLUMN IF EXISTS numero;
  DROP TABLE IF EXISTS folios_tienda;
  RAISE NOTICE 'Folios por tienda borrados';
END $$;
