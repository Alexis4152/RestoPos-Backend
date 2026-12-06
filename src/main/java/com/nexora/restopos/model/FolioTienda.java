package com.nexora.restopos.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * Contadores consecutivos por tienda: el último folio de venta (el "C-216" del ticket) y el último
 * número de orden (#418). Cada tienda lleva los suyos, sin mezclarse con las demás.
 * <p>
 * Se mapea solo para que la tabla exista (ddl-auto); se lee y se incrementa únicamente con SQL en
 * {@link com.nexora.restopos.service.FolioService}, en una sola sentencia con bloqueo de fila, para
 * que dos ventas al mismo tiempo nunca saquen el mismo número. Nunca se guarda con JPA.
 */
@Entity
@Table(name = "folios_tienda")
@Getter
@NoArgsConstructor
public class FolioTienda {

    @Id
    @Column(name = "tienda_id")
    private Long tiendaId;

    @Column(name = "ultimo_folio_cuenta", nullable = false)
    private Long ultimoFolioCuenta;

    @Column(name = "ultimo_numero_orden", nullable = false)
    private Long ultimoNumeroOrden;
}
