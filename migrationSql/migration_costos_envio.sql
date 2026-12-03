-- Costos de envío a domicilio por zona: cada tienda arma su lista ("Centro" $30, "Zona norte" $50...)
-- y al capturar un pedido a domicilio se elige cuál aplica. Uno es el predeterminado (viene elegido
-- y es el que cobra la página web). La app crea la tabla sola (ddl-auto) y convierte el costo único
-- de antes (tienda_info.costo_envio_domicilio) en el primer costo ("Envío") la primera vez que se
-- consulta; este script deja todo listo de una vez.
-- Deshacer: rollback_costos_envio.sql
DO $$
BEGIN
  CREATE TABLE IF NOT EXISTS costos_envio (
    id             bigserial PRIMARY KEY,
    tienda_id      bigint NOT NULL REFERENCES tiendas(id),
    nombre         varchar(40) NOT NULL,
    costo          numeric(12,2) NOT NULL,
    activo         boolean NOT NULL DEFAULT true,
    predeterminado boolean NOT NULL DEFAULT false,
    created_at     timestamp
  );
  CREATE INDEX IF NOT EXISTS idx_costos_envio_tienda ON costos_envio (tienda_id);
  -- Un solo predeterminado por tienda.
  CREATE UNIQUE INDEX IF NOT EXISTS ux_costos_envio_predeterminado ON costos_envio (tienda_id) WHERE predeterminado;

  ALTER TABLE ordenes ADD COLUMN IF NOT EXISTS costo_envio_id bigint;

  -- El costo único de antes pasa a ser el primer costo de cada tienda que aún no tenga lista.
  INSERT INTO costos_envio (tienda_id, nombre, costo, activo, predeterminado, created_at)
  SELECT ti.tienda_id, 'Envío', ti.costo_envio_domicilio, true, true, now()
  FROM tienda_info ti
  WHERE ti.costo_envio_domicilio > 0
    AND NOT EXISTS (SELECT 1 FROM costos_envio ce WHERE ce.tienda_id = ti.tienda_id);

  RAISE NOTICE 'Costos de envío listos';
END $$;
