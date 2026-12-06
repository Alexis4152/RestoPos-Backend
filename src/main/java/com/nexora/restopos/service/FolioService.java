package com.nexora.restopos.service;

import com.nexora.restopos.model.Tienda;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Folios consecutivos por tienda (tabla {@code folios_tienda}, ver {@link com.nexora.restopos.model.FolioTienda}):
 * el folio de venta de cada cuenta ("C-216") y el número de cada orden (#418). Antes salían del id
 * general, compartido entre todas las tiendas, y se mezclaban.
 * <p>
 * La primera vez que una tienda pide un número, su contador arranca desde el más alto que ya
 * tenía (los tickets ya impresos no cambian); de ahí en adelante va de uno en uno. El incremento es
 * un solo UPDATE con bloqueo de fila: dos ventas simultáneas de la misma tienda se forman y nunca
 * sacan el mismo número; si la transacción se deshace, el número se libera con ella.
 */
@Service
@RequiredArgsConstructor
public class FolioService {

    private final JdbcTemplate jdbc;

    /** Siguiente folio de venta de la tienda (el número del "C-216"). */
    @Transactional
    public long siguienteFolioCuenta(Tienda tienda) {
        return siguiente(tienda.getId(), "ultimo_folio_cuenta");
    }

    /** Siguiente número de orden de la tienda; null si la orden no tiene tienda. */
    @Transactional
    public Long siguienteNumeroOrden(Tienda tienda) {
        return tienda == null ? null : siguiente(tienda.getId(), "ultimo_numero_orden");
    }

    private long siguiente(Long tiendaId, String columna) {
        String sql = "UPDATE folios_tienda SET " + columna + " = " + columna + " + 1 WHERE tienda_id = ? RETURNING " + columna;
        List<Long> r = jdbc.queryForList(sql, Long.class, tiendaId);
        if (!r.isEmpty()) return r.get(0);
        // Primera vez de esta tienda: los contadores arrancan desde lo más alto que ya tenía.
        jdbc.update("""
                INSERT INTO folios_tienda (tienda_id, ultimo_folio_cuenta, ultimo_numero_orden)
                VALUES (?,
                  (SELECT COALESCE(MAX(CAST(SUBSTRING(c.ticket_folio FROM 3) AS bigint)), 0)
                     FROM cuentas c JOIN ordenes o ON o.id = c.orden_id
                    WHERE o.tienda_id = ? AND c.ticket_folio ~ '^C-[0-9]+$'),
                  (SELECT COALESCE(MAX(COALESCE(o.numero, o.id)), 0) FROM ordenes o WHERE o.tienda_id = ?))
                ON CONFLICT (tienda_id) DO NOTHING
                """, tiendaId, tiendaId, tiendaId);
        return jdbc.queryForObject(sql, Long.class, tiendaId);
    }
}
