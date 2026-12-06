-- Folios consecutivos por tienda: el folio de venta ("C-216") y el número de orden (#418) ya no salen
-- del id general (compartido entre tiendas): cada tienda lleva sus propios contadores en folios_tienda.
-- Las ventas y órdenes de antes conservan su número; cada tienda sigue desde el más alto que ya tenía.
-- La app crea la tabla y los contadores sola (ddl-auto y FolioService); este script deja todo listo
-- de una vez. Deshacer: rollback_folios_tienda.sql
DO $$
BEGIN
  CREATE TABLE IF NOT EXISTS folios_tienda (
    tienda_id           bigint PRIMARY KEY REFERENCES tiendas(id),
    ultimo_folio_cuenta bigint NOT NULL,
    ultimo_numero_orden bigint NOT NULL
  );

  -- Número de cada orden dentro de su tienda; las de antes se quedan con el que ya mostraban (su id).
  ALTER TABLE ordenes ADD COLUMN IF NOT EXISTS numero bigint;
  UPDATE ordenes SET numero = id WHERE numero IS NULL AND tienda_id IS NOT NULL;
  CREATE UNIQUE INDEX IF NOT EXISTS ux_ordenes_tienda_numero ON ordenes (tienda_id, numero) WHERE numero IS NOT NULL;

  -- Contadores de cada tienda, desde lo más alto que ya tenía.
  INSERT INTO folios_tienda (tienda_id, ultimo_folio_cuenta, ultimo_numero_orden)
  SELECT t.id,
    (SELECT COALESCE(MAX(CAST(SUBSTRING(c.ticket_folio FROM 3) AS bigint)), 0)
       FROM cuentas c JOIN ordenes o ON o.id = c.orden_id
      WHERE o.tienda_id = t.id AND c.ticket_folio ~ '^C-[0-9]+$'),
    (SELECT COALESCE(MAX(COALESCE(o.numero, o.id)), 0) FROM ordenes o WHERE o.tienda_id = t.id)
  FROM tiendas t
  ON CONFLICT (tienda_id) DO NOTHING;

  RAISE NOTICE 'Folios por tienda listos';
END $$;
