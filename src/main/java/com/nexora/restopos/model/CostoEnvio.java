package com.nexora.restopos.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Un costo de envío a domicilio de una {@link Tienda}, con nombre (ej. "Centro" $30, "Zona norte"
 * $50). Al capturar un pedido a domicilio se elige cuál aplica; viene elegido el
 * {@code predeterminado} (uno por tienda), que también es el que cobra la página web.
 * <p>
 * Desactivado deja de ofrecerse al capturar pedidos; los pedidos que ya lo tienen no cambian
 * (la línea de envío guarda su propio nombre y monto).
 */
@Entity
@Table(name = "costos_envio", indexes = @Index(name = "idx_costos_envio_tienda", columnList = "tienda_id"))
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class CostoEnvio {

    public static final int MAX_NOMBRE = 40;

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "tienda_id", nullable = false)
    private Tienda tienda;

    @Column(nullable = false, length = MAX_NOMBRE)
    private String nombre;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal costo;

    @Column(nullable = false, columnDefinition = "boolean default true")
    @Builder.Default
    private Boolean activo = true;

    @Column(nullable = false, columnDefinition = "boolean default false")
    @Builder.Default
    private Boolean predeterminado = false;

    @CreationTimestamp
    private LocalDateTime createdAt;
}
