package com.nexora.restopos.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

/**
 * Tienda (sucursal/negocio) del sistema multi-tenant: la unidad de aislamiento a la que
 * pertenecen usuarios, roles, productos, categorías, ventas y cortes de caja.
 * <p>
 * Salvo el usuario de plataforma SUPER_ADMIN (que no pertenece a ninguna tienda y ve todo,
 * ver {@code TenantScope}), cada dato de negocio queda acotado a su {@code tienda}, y las
 * consultas se filtran por {@code tienda.id} para garantizar el aislamiento entre negocios.
 * <p>
 * {@code primaryColor} y {@code logoPath} permiten personalizar la apariencia del portal
 * para esta tienda (color de marca y logo); los datos fiscales/de contacto usados en el
 * ticket impreso viven aparte, en {@link TiendaInfo}.
 * <p>
 * Se elimina mediante borrado suave ({@code isActive=false} + {@code deletedBy}/{@code deletedAt}).
 */
@Entity
@Table(name = "tiendas")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class Tienda {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 150)
    private String name;

    @Column(nullable = false)
    @Builder.Default
    private Boolean isActive = true;

    // color de marca elegido por el ADMIN de esta tienda (hex, ej. "#155dea");
    // null = usa el azul Nexora por default en el frontend
    @Column(length = 7)
    private String primaryColor;

    // ruta pública del logo subido por el ADMIN de esta tienda (ej. "/uploads/logos/tienda-1-xxx.png");
    // null = usa el logo de Nexora por default en el frontend
    @Column(length = 255)
    private String logoPath;

    // Usuario de plataforma con rol SUPERVISOR a cargo de esta tienda (null = sin supervisor
    // asignado, o la tienda solo la administra SUPER_ADMIN directamente). Un SUPERVISOR puede
    // tener varias tiendas a su cargo; ver TenantScope para cómo esto acota su visibilidad.
    // LAZY + JsonIgnoreProperties por el mismo motivo que createdBy/updatedBy/deletedBy: evita
    // que Jackson expanda su role/tienda al serializar (User→role→tienda→... sería un ciclo).
    @JsonIgnoreProperties({"role", "tienda", "createdBy", "updatedBy", "deletedBy"})
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "supervisor_id")
    private User supervisor;

    // LAZY: evita el ciclo User→Tienda(EAGER)→createdBy(User)→Tienda→... (User carga su Tienda en EAGER).
    // JsonIgnoreProperties evita además que, al serializar, Jackson expanda role/tienda de
    // este User anidado — sin esto, Tienda.updatedBy→role→tienda→updatedBy→... es un ciclo
    // infinito real (lo que rompía /api/auth/login y /api/auth/me en producción).
    @JsonIgnoreProperties({"role", "tienda", "createdBy", "updatedBy", "deletedBy"})
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by_user_id")
    private User createdBy;

    @JsonIgnoreProperties({"role", "tienda", "createdBy", "updatedBy", "deletedBy"})
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "updated_by_user_id")
    private User updatedBy;

    @JsonIgnoreProperties({"role", "tienda", "createdBy", "updatedBy", "deletedBy"})
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "deleted_by_user_id")
    private User deletedBy;

    private LocalDateTime deletedAt;

    // Conteo ciego al cerrar corte: el cajero (no un ADMIN/SUPERVISOR) no ve el efectivo
    // esperado ni sus ventas en efectivo mientras su corte está abierto; cuenta, cierra y
    // solo entonces ve la diferencia — así no puede "ajustar" su conteo para que cuadre.
    // Opcional por tienda ("Datos de la tienda"), apagado por default.
    @Column(nullable = false, columnDefinition = "boolean default false")
    @Builder.Default
    private Boolean blindCashCount = false;

    // Cómo toman orden los meseros por default: DETALLADO (plano de mesas, comensal por
    // producto, primero marcar entregado y luego cuenta) o RAPIDO (mis mesas, menú directo,
    // opciones sugeridas, entregar y cobrar en un paso). Cada mesero puede cambiarlo en su
    // dispositivo; esto es solo el valor con el que arranca. Ver "Datos de la tienda".
    @Column(nullable = false, length = 10, columnDefinition = "varchar(10) default 'DETALLADO'")
    @Builder.Default
    private String modoToma = "DETALLADO";

    // Tope de propina, en % del consumo (1–100): el cajero no puede registrar una propina
    // mayor, ni en porcentaje ni en monto fijo (evita montos absurdos por un dedo de más).
    // Lo ajusta el admin o supervisor en "Datos de la tienda"; 50 por default.
    @Column(nullable = false, columnDefinition = "integer default 50")
    @Builder.Default
    private Integer propinaMaxPorcentaje = 50;

    // Consumo local: cargo por pieza que quien toma la orden en el punto de venta le pone a cada
    // producto que se consume en el restaurante (nunca en pedidos en línea). El cliente no ve la
    // leyenda: va incluido en el precio. Lo activa el admin (o superior) en "Datos de la tienda".
    @Column(nullable = false, columnDefinition = "boolean default false")
    @Builder.Default
    private Boolean consumoLocalActivo = false;

    @Column(nullable = false, precision = 12, scale = 2, columnDefinition = "numeric(12,2) default 10")
    @Builder.Default
    private java.math.BigDecimal consumoLocalMonto = new java.math.BigDecimal("10.00");

    // Quién imprime la cuenta por pagar (las 2 copias cliente/comercio): CAJERO (quien cobra,
    // con la sección Cortes de caja), MESERO (quien no cobra) o AMBOS. ADMIN, SUPERVISOR y
    // SUPER_ADMIN siempre pueden. Solo lo cambia el SUPER_ADMIN (ver ImpresionCuentaPolicy).
    @Column(nullable = false, length = 10, columnDefinition = "varchar(10) default 'CAJERO'")
    @Builder.Default
    private String imprimeCuenta = "CAJERO";

    // Envío a cocina. true: el botón dice "Enviar a cocina" y la comanda sale en la impresora
    // de COCINA (configurada en la estación de impresión). false: el botón dice "Crear orden" y
    // la comanda sale en la impresora normal de tickets. La pantalla de Cocina funciona igual
    // en ambos casos. Solo lo cambia el SUPER_ADMIN (ver ComandaService / ComandaTicketService).
    @Column(nullable = false, columnDefinition = "boolean default true")
    @Builder.Default
    private Boolean enviarACocina = true;

    // Seguimiento del repartidor en los pedidos a domicilio capturados en el punto de venta.
    // true: van a la pantalla Entregas (el repartidor lo toma, sale y cobra al entregar).
    // false: para restaurantes con repartidores externos; se cobran en caja y se marcan
    // entregados como un pedido para llevar. Los de la página web siempre llevan seguimiento.
    // Solo lo cambia el SUPER_ADMIN.
    @Column(nullable = false, columnDefinition = "boolean default true")
    @Builder.Default
    private Boolean seguimientoRepartidor = true;

    // El supervisor (dueño) recibe el reporte de fin de día de cada caja por default; puede
    // desactivarlo si prefiere que solo les llegue a los destinatarios que configuró (ver
    // CashReportRecipient / CashReportRecipientService).
    @Column(nullable = false, columnDefinition = "boolean default true")
    @Builder.Default
    private Boolean reportToSupervisor = true;

    // Cierre automático de caja de esta tienda (ver CashCutAutoCloseJob): hora "HH:mm" a la
    // que se cierran los cortes que sigan abiertos y sale el reporte de fin de día de las
    // cajas que no lo hicieron. null = esta tienda no tiene cierre automático. Solo la
    // cambia el SUPER_ADMIN (TiendaService#updateCashClose).
    @Column(length = 5)
    private String cashCloseTime;

    // Cuándo corrió por última vez el cierre automático de esta tienda: así no se repite si
    // el servidor se reinicia, y si se perdió la hora se pone al día dentro de la ventana
    // (ver CashCloseSchedule).
    private LocalDateTime lastCashCloseAt;

    @CreationTimestamp
    private LocalDateTime createdAt;

    @UpdateTimestamp
    private LocalDateTime updatedAt;
}
