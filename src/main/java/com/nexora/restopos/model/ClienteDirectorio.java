package com.nexora.restopos.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

/**
 * Cliente que ha pedido en caja (para llevar, recoger, a domicilio...): UNA ficha por persona y
 * tienda con sus datos más recientes, para autocompletar el siguiente pedido. Cada pedido la
 * actualiza (si cambió de número o de casa, se queda lo nuevo); no guarda historial.
 * <p>
 * Cada pedido queda ligado a la ficha por su id ({@code ordenes.cliente_directorio_id}); de ahí
 * sale cuántos pedidos ha hecho. El teléfono ({@code telefonoClave}, últimos 10 dígitos) solo
 * sirve para encontrar la ficha cuando no se eligió de la lista. No es una cuenta: los clientes
 * con cuenta en la página web están en {@link Cliente}.
 */
@Entity
@Table(name = "clientes_directorio",
        uniqueConstraints = @UniqueConstraint(name = "uk_clientes_directorio_tel", columnNames = {"tienda_id", "telefono_clave"}))
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class ClienteDirectorio {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "tienda_id", nullable = false)
    private Tienda tienda;

    @Column(nullable = false, length = 100)
    private String nombre;

    @Column(nullable = false, length = 30)
    private String telefono;

    // Solo dígitos, los últimos 10 (sin lada, espacios ni guiones): así se reconoce a la persona.
    @Column(name = "telefono_clave", nullable = false, length = 10)
    private String telefonoClave;

    // Última dirección a domicilio (null si nunca ha pedido a domicilio).
    @Column(length = 100)
    private String calle;

    @Column(length = 70)
    private String colonia;

    @Column(name = "codigo_postal", length = 10)
    private String codigoPostal;

    @Column(length = 200)
    private String direccion;

    @Column(name = "ultimo_pedido_at")
    private LocalDateTime ultimoPedidoAt;

    @CreationTimestamp
    private LocalDateTime createdAt;

    @UpdateTimestamp
    private LocalDateTime updatedAt;
}
