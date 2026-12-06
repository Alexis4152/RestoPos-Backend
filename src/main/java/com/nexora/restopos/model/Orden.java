package com.nexora.restopos.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonManagedReference;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Comanda de un servicio: agrupa los {@link OrdenDetalle} pedidos, sus {@link Comensal}es, y
 * (si no es para llevar) la {@link Mesa} donde se está atendiendo. Se cobra a través de una o
 * más {@link Cuenta} (total, por comensal o personalizada) hasta quedar {@code PAGADA}.
 */
@Entity
@Table(name = "ordenes")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
@EntityListeners(com.nexora.restopos.service.CambiosListener.class)
public class Orden {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Bloqueo optimista: si dos personas modifican la misma orden a la vez (ej. dos
    // repartidores "Lo llevo yo", dos personas aceptando el mismo pedido web), la segunda
    // recibe un 409 en vez de pisar en silencio el cambio de la primera. "default 0" para que
    // las órdenes que ya existían tengan versión al agregar la columna.
    @Version
    @Column(nullable = false, columnDefinition = "bigint default 0")
    private Long version;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "tienda_id")
    private Tienda tienda;

    // null = orden para llevar/sin mesa
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "mesa_id")
    private Mesa mesa;

    @JsonIgnoreProperties({"role", "tienda", "createdBy", "updatedBy", "deletedBy"})
    @ManyToOne(fetch = FetchType.EAGER)
    // null solo en un pedido web todavía sin aceptar (lo "toma" quien lo acepta, ver
    // OrdenService#aceptarPedidoWeb). La columna se vuelve nullable en WebPedidosMigration.
    @JoinColumn(name = "mesero_id")
    private User mesero;

    @Column(nullable = false)
    @Builder.Default
    private Integer numeroComensales = 1;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private OrdenEstado estado = OrdenEstado.ABIERTA;

    @Column(columnDefinition = "TEXT")
    private String notas;

    // Solo tiene sentido para una orden para llevar (mesa == null) — opcional, capturada al
    // abrir la orden (ver OrdenCreateRequest/Takeaway.jsx), para que el mesero sepa a dónde
    // entregarla sin tener que preguntarle otra vez al cliente.
    @Column(length = 200)
    private String direccion;

    // Dirección en partes (ver util.Direccion). "direccion" guarda la dirección completa armada.
    @Column(length = 100)
    private String calle;

    @Column(length = 70)
    private String colonia;

    @Column(name = "codigo_postal", length = 10)
    private String codigoPostal;

    // Obligatorios para una orden para llevar (mesa == null), ver OrdenService#abrir: a quién
    // se le entrega y cómo contactarlo. Null en órdenes de mesa.
    @Column(length = 100)
    private String clienteNombre;

    @Column(length = 30)
    private String clienteTelefono;

    // De dónde vino la orden: "POS" (capturada por el personal) o "WEB" (página pública).
    // String y no enum a propósito: un enum nuevo exigiría tocar el CHECK que Hibernate generó.
    @Column(nullable = false, length = 10, columnDefinition = "varchar(10) default 'POS'")
    @Builder.Default
    private String origen = "POS";

    // Pedido web recién llegado: el personal debe aceptarlo antes de que cocina lo vea.
    @Column(nullable = false, columnDefinition = "boolean default false")
    @Builder.Default
    private Boolean pendienteAceptar = false;

    // Solo pedidos web: cómo dijo el cliente que va a pagar (EFECTIVO/TARJETA/TRANSFERENCIA)
    // y si es para recoger o a domicilio (RECOGER/DOMICILIO). Informativo para el personal.
    @Column(length = 20)
    private String metodoPago;

    // Pedido web en efectivo: con cuánto dijo el cliente que paga (billete). El cambio a
    // llevar es pagaCon - total. null = no lo indicó o no es efectivo.
    @Column(precision = 12, scale = 2)
    private BigDecimal pagaCon;

    // Sin mesa: PARA_LLEVAR / COMER_AQUI / RECOGER / DOMICILIO (los de la web solo RECOGER o
    // DOMICILIO). Ver OrdenService#abrir y #etiquetaTipoEntrega.
    @Column(length = 20)
    private String tipoEntrega;

    // Solo pedidos web: código aleatorio (no adivinable) con el que el cliente consulta su
    // pedido en la página pública — ver OrdenService#estadoPedidoWeb. Nunca se expone en la API
    // del personal (JsonIgnore); al cliente se le entrega una sola vez, al crear el pedido.
    @JsonIgnore
    @Column(length = 64, unique = true)
    private String trackingToken;

    // Llave que manda la página web en cada intento de enviar un pedido (header
    // Idempotency-Key): si el mismo envío llega dos veces (doble clic, red lenta que reintenta),
    // se devuelve el pedido ya creado en vez de crear otro. Ver PublicController#crearPedido.
    @JsonIgnore
    @Column(length = 64, unique = true)
    private String idempotencyKey;

    // Solo envíos a domicilio: quién lo lleva (lo "toma" desde la pantalla Entregas) y cuándo
    // se le entregó al cliente. Ver DeliveryService.
    @JsonIgnoreProperties({"role", "tienda", "createdBy", "updatedBy", "deletedBy"})
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "repartidor_id")
    private User repartidor;

    // Cuándo lo tomó el repartidor actual ("Lo llevo yo"); null si nadie lo ha tomado o lo soltó.
    private LocalDateTime tomadaAt;

    private LocalDateTime entregadaAt;

    // Cuándo el repartidor marcó "Voy en camino" (solo se puede después de que el restaurante
    // se lo entregó, ver DeliveryService#enCamino). A partir de aquí el cliente ve "En camino".
    private LocalDateTime enCaminoAt;

    // Pedido web a domicilio pagado por transferencia: foto del comprobante que subió el
    // cliente (ruta relativa en la carpeta PRIVADA app.private-uploads.dir, no es pública: se
    // lee por GET /api/comprobantes/orden/{id} con sesión del personal). Mientras no la suba,
    // el repartidor lo ve "Por cobrar".
    @Column(length = 255)
    private String comprobantePath;

    private LocalDateTime comprobanteAt;

    // Lo decide el cliente al subir el comprobante: true = la transferencia incluye el costo
    // de envío; false = transfirió solo los platillos y el envío se le paga en efectivo al repartidor.
    private Boolean transferenciaIncluyeEnvio;

    // Cliente registrado de la página web que hizo el pedido (null = invitado o pedido de caja).
    @JsonIgnoreProperties({"tienda"})
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "cliente_id")
    private Cliente cliente;

    // Ficha del directorio de clientes de la tienda (pedidos de caja con teléfono). null = sin ficha.
    @com.fasterxml.jackson.annotation.JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cliente_directorio_id")
    private ClienteDirectorio clienteDirectorio;

    // Reseña que deja el cliente registrado cuando su pedido ya terminó (ver ClienteService#resenar).
    private Integer resenaEstrellas;

    @Column(columnDefinition = "TEXT")
    private String resenaComentario;

    private LocalDateTime resenaAt;

    // Reporte de cómo llegó el pedido, del cliente registrado, dentro de las 24 h posteriores a
    // la entrega (ver ClienteService#reportar): BIEN, MAL o FALTANTE, con los productos
    // afectados (nombres separados por coma) y un comentario opcional.
    @Column(length = 20)
    private String reporteTipo;

    @Column(columnDefinition = "TEXT")
    private String reporteProductos;

    @Column(columnDefinition = "TEXT")
    private String reporteComentario;

    private LocalDateTime reporteAt;

    // A domicilio sin seguimiento del repartidor (la tienda lo tenía apagado al capturarlo, ver
    // Tienda.seguimientoRepartidor): no va a Entregas; se cobra en caja y se entrega como para llevar.
    @Column(name = "sin_seguimiento", nullable = false, columnDefinition = "boolean default false")
    @Builder.Default
    private Boolean sinSeguimiento = false;

    // A domicilio: el costo de envío elegido al capturarlo (ver CostoEnvio), para saber cuál está
    // puesto al cambiarlo. La línea de envío guarda su propio nombre y monto; null = sin envío o
    // pedido de antes de los costos por zona.
    @Column(name = "costo_envio_id")
    private Long costoEnvioId;

    // Número de la orden dentro de su tienda (#418), consecutivo por tienda (ver FolioService). Las
    // órdenes de antes no lo tienen: se muestran con su id, que era su número.
    @Column(name = "numero")
    private Long numero;

    /** El número que ve la gente: el de la tienda o, en órdenes de antes, el id. */
    public Long numeroVisible() {
        return numero != null ? numero : id;
    }

    @Column(nullable = false, precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal subtotal = BigDecimal.ZERO;

    @Column(nullable = false, precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal descuento = BigDecimal.ZERO;

    @Column(nullable = false, precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal impuesto = BigDecimal.ZERO;

    @Column(nullable = false, precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal total = BigDecimal.ZERO;

    // EAGER a propósito: jackson-datatype-hibernate6 serializa una colección LAZY no
    // inicializada como null en vez de cargarla, así que sin EAGER el frontend nunca vería
    // los comensales/productos de la orden.
    @JsonManagedReference
    @OneToMany(mappedBy = "orden", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    @Builder.Default
    private List<Comensal> comensales = new ArrayList<>();

    @JsonManagedReference
    @OneToMany(mappedBy = "orden", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    @Builder.Default
    private List<OrdenDetalle> items = new ArrayList<>();

    @CreationTimestamp
    private LocalDateTime openedAt;

    @UpdateTimestamp
    private LocalDateTime updatedAt;

    private LocalDateTime closedAt;

    // Cuándo quedó todo pagado. Pagado y entregado son cosas distintas: en para llevar, comer
    // aquí y recoger se puede pagar antes de recibir, y mientras falte entregar algo la orden
    // sigue abierta (cocina la sigue viendo). Se cierra (PAGADA) al entregar lo último.
    @Column(name = "pagado_at")
    private LocalDateTime pagadoAt;

    // Folio de la transferencia o del voucher que capturó el repartidor al entregar.
    @Column(name = "referencia_pago", length = 100)
    private String referenciaPago;

    @JsonIgnoreProperties({"role", "tienda", "createdBy", "updatedBy", "deletedBy"})
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cancelled_by_user_id")
    private User cancelledBy;

    private LocalDateTime cancelledAt;

    @Column(length = 255)
    private String motivoCancelacion;
}
