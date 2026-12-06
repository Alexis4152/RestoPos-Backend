package com.nexora.restopos.service;

import com.nexora.restopos.dto.CuentaCreateRequest;
import com.nexora.restopos.dto.CuentaItemRequest;
import com.nexora.restopos.dto.VentaResumen;
import com.nexora.restopos.model.*;
import com.nexora.restopos.repository.CuentaDetalleRepository;
import com.nexora.restopos.repository.CuentaRepository;
import com.nexora.restopos.repository.OrdenDetalleRepository;
import com.nexora.restopos.security.TenantScope;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Crea y cancela {@link Cuenta}s: agrupa un subconjunto de los {@link OrdenDetalle} pendientes
 * de una {@link Orden} (total, por comensal, o una selección personalizada) para cobrarse.
 *
 * <p>La garantía de "nunca cobrar dos veces" descansa en {@code OrdenDetalle.cantidadFacturada}
 * + su {@code @Version}: cada línea que se incluye en una cuenta incrementa su cantidad
 * facturada dentro de la misma transacción, y si dos peticiones intentan facturar la misma
 * línea al mismo tiempo, Hibernate rechaza la segunda escritura con un error de bloqueo
 * optimista en vez de dejar pasar ambas.</p>
 */
@Service
@RequiredArgsConstructor
public class CuentaService {

    private final CuentaRepository cuentaRepository;
    private final CuentaDetalleRepository cuentaDetalleRepository;
    private final OrdenDetalleRepository ordenDetalleRepository;
    private final OrdenService ordenService;
    private final FolioService folioService;
    private final TenantScope tenantScope;
    private final AuditoriaService auditoriaService;
    private final jakarta.persistence.EntityManager entityManager;

    public Cuenta findById(Long id) {
        return cuentaRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Cuenta no encontrada: " + id));
    }

    public Cuenta findById(Long id, User actor) {
        Cuenta c = findById(id);
        Long scope = tenantScope.scopeId(actor);
        if (scope != null && (c.getOrden().getTienda() == null || !scope.equals(c.getOrden().getTienda().getId()))) {
            throw new IllegalArgumentException("Cuenta no encontrada: " + id);
        }
        return c;
    }

    /**
     * Cuenta bloqueada hasta que termine la transacción, con sus datos recién leídos: quien
     * llegue después espera y ya ve el saldo actualizado, así dos cobros simultáneos no pueden
     * pasar los dos la validación del saldo. Debe llamarse dentro de una transacción.
     */
    public Cuenta bloquear(Long id, User actor) {
        Cuenta c = cuentaRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new IllegalArgumentException("Cuenta no encontrada: " + id));
        entityManager.refresh(c); // la consulta no relee una cuenta que ya estaba cargada
        Long scope = tenantScope.scopeId(actor);
        if (scope != null && (c.getOrden().getTienda() == null || !scope.equals(c.getOrden().getTienda().getId()))) {
            throw new IllegalArgumentException("Cuenta no encontrada: " + id);
        }
        return c;
    }

    public List<Cuenta> findAllByOrden(Long ordenId, User actor) {
        ordenService.findById(ordenId, actor); // valida acceso a la orden
        return cuentaRepository.findByOrdenIdOrderByCreatedAtAsc(ordenId);
    }

    // BETWEEN siempre necesita las dos fechas: Postgres no logra inferir el tipo de un
    // parámetro timestamp nulo (mismo caso que en UserService/CashCutService.findAll).
    private static final LocalDateTime MIN_DATE = LocalDateTime.of(2000, 1, 1, 0, 0);
    private static final LocalDateTime MAX_DATE = LocalDateTime.of(2100, 1, 1, 0, 0);

    /**
     * Búsqueda paginada de cuentas (ventas) para el módulo de Ventas: qué se ha vendido,
     * filtrable por rango de fecha, estado (pendiente/pagada/cancelada) y método de pago,
     * acotado a la tienda del actor (o todas, si es SUPER_ADMIN sin tienda elegida).
     *
     * @param from fecha mínima de creación de la cuenta (inclusiva), o null para sin límite inferior
     * @param to fecha máxima de creación de la cuenta (inclusiva), o null para sin límite superior
     * @param estado filtro por estado de la cuenta, o null para no filtrar
     * @param metodo filtro por método de pago (de cualquiera de sus pagos no cancelados), o null para no filtrar
     * @param pageable paginación/orden solicitados
     * @param actor usuario que realiza la consulta; acota el resultado a su tienda
     * @return página de cuentas que cumplen los filtros
     */
    public Page<Cuenta> search(LocalDateTime from, LocalDateTime to, CuentaEstado estado, PaymentMethod metodo,
                                Pageable pageable, User actor) {
        LocalDateTime effectiveFrom = from != null ? from : MIN_DATE;
        LocalDateTime effectiveTo = to != null ? to : MAX_DATE;
        return cuentaRepository.search(tenantScope.scopeId(actor), effectiveFrom, effectiveTo, estado, metodo, pageable);
    }

    /**
     * Búsqueda paginada para el módulo de Ventas, agrupada por {@link Orden}: una orden puede
     * haberse cobrado con una mezcla de cuentas (Total, Por comensal, Personalizada), y aquí se
     * resume en un solo {@link VentaResumen} por orden en vez de una fila por cada cuenta suelta.
     * <p>
     * Los filtros y la página se resuelven en SQL (ver {@link CuentaRepository#searchVentaIds},
     * que también calcula el estado agregado); después solo se cargan las cuentas de las órdenes
     * de la página para armar su desglose.
     *
     * @param from fecha mínima de creación de alguna cuenta de la orden, o null para sin límite
     * @param to fecha máxima de creación de alguna cuenta de la orden, o null para sin límite
     * @param estado filtro por el estado agregado de la orden, o null para no filtrar
     * @param metodo filtro por método de pago (de cualquier cuenta/pago no cancelado de la orden), o null
     * @param pageable paginación solicitada
     * @param actor usuario que realiza la consulta; acota el resultado a su tienda
     */
    public Page<VentaResumen> searchVentas(LocalDateTime from, LocalDateTime to, CuentaEstado estado, PaymentMethod metodo,
                                            Pageable pageable, User actor) {
        LocalDateTime effectiveFrom = from != null ? from : MIN_DATE;
        LocalDateTime effectiveTo = to != null ? to : MAX_DATE;
        Long tiendaId = tenantScope.scopeId(actor);

        String estadoTxt = estado != null ? estado.name() : null;
        String metodoTxt = metodo != null ? metodo.name() : null;

        long total = cuentaRepository.countVentas(tiendaId, effectiveFrom, effectiveTo, estadoTxt, metodoTxt);
        if (total == 0) return new PageImpl<>(List.of(), pageable, 0);
        List<Long> ordenIds = cuentaRepository.searchVentaIds(tiendaId, effectiveFrom, effectiveTo, estadoTxt, metodoTxt,
                pageable.getPageSize(), pageable.getOffset());
        if (ordenIds.isEmpty()) return new PageImpl<>(List.of(), pageable, total);

        Map<Long, List<Cuenta>> cuentasPorOrden = cuentaRepository.findByOrdenIdInOrderByCreatedAtAsc(ordenIds).stream()
                .collect(Collectors.groupingBy(c -> c.getOrden().getId()));

        // Mismo orden que devolvió la consulta (cuenta más reciente primero).
        List<VentaResumen> resumenes = ordenIds.stream()
                .filter(cuentasPorOrden::containsKey)
                .map(id -> buildResumen(id, cuentasPorOrden.get(id)))
                .toList();
        return new PageImpl<>(resumenes, pageable, total);
    }

    /** Arma el resumen de una orden a partir de todas sus cuentas ya cargadas (nunca vacías: viene de {@code searchVentaIds}). */
    private VentaResumen buildResumen(Long ordenId, List<Cuenta> cuentas) {
        Orden orden = cuentas.get(0).getOrden();
        BigDecimal total = cuentas.stream()
                .filter(c -> c.getEstado() != CuentaEstado.CANCELADA)
                .map(Cuenta::getTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        LocalDateTime fecha = cuentas.stream().map(Cuenta::getCreatedAt).max(Comparator.naturalOrder()).orElse(orden.getOpenedAt());
        return VentaResumen.builder()
                .ordenId(ordenId)
                .ordenNumero(orden.numeroVisible())
                .mesa(orden.getMesa())
                .mesero(orden.getMesero())
                .fecha(fecha)
                .total(total)
                .estado(calcularEstadoAgregado(cuentas))
                .ordenEstado(orden.getEstado())
                .cuentas(cuentas)
                .build();
    }

    /**
     * Estado agregado de una orden a partir de sus cuentas: PAGADA solo si TODAS las cuentas no
     * canceladas ya se cobraron; CANCELADA si TODAS sus cuentas están canceladas; PENDIENTE en
     * cualquier otro caso, incluida una mezcla de cuentas pagadas y pendientes — se prefirió no
     * inventar un tercer estado "parcial" para no tener que enseñarle uno nuevo al cajero.
     */
    private CuentaEstado calcularEstadoAgregado(List<Cuenta> cuentas) {
        List<Cuenta> activas = cuentas.stream().filter(c -> c.getEstado() != CuentaEstado.CANCELADA).toList();
        if (activas.isEmpty()) return CuentaEstado.CANCELADA;
        boolean todasPagadas = activas.stream().allMatch(c -> c.getEstado() == CuentaEstado.PAGADA);
        return todasPagadas ? CuentaEstado.PAGADA : CuentaEstado.PENDIENTE;
    }

    /** Detalle de una "venta" (orden) para el módulo de Ventas — mismo resumen que arma {@link #searchVentas}, para una sola orden. */
    public VentaResumen findVentaByOrdenId(Long ordenId, User actor) {
        Orden orden = ordenService.findById(ordenId, actor); // valida acceso a la orden
        List<Cuenta> cuentas = cuentaRepository.findByOrdenIdOrderByCreatedAtAsc(ordenId);
        if (cuentas.isEmpty()) throw new IllegalArgumentException("Esta orden no tiene ninguna cuenta generada");
        return buildResumen(orden.getId(), cuentas);
    }

    /** Usado por {@link PagoService} para persistir los cambios de totales/estado tras un pago. */
    public Cuenta save(Cuenta cuenta) {
        return cuentaRepository.save(cuenta);
    }

    /**
     * Generar cuenta desde el punto de venta (botón "Generar cuenta"). Un pedido de la página
     * web a domicilio no se cobra aquí: lo cobra el repartidor al entregarlo (DeliveryService,
     * que llama directo a {@link #crear}).
     */
    @Transactional
    public Cuenta crearEnCaja(Long ordenId, CuentaCreateRequest req, User actor) {
        Orden orden = ordenService.findById(ordenId, actor);
        if ("WEB".equals(orden.getOrigen()) && "DOMICILIO".equals(orden.getTipoEntrega())) {
            throw new IllegalStateException("Este pedido web a domicilio lo cobra el repartidor al entregarlo");
        }
        // En mesa solo se cobra lo que ya se entregó. Para llevar, comer aquí y recoger se puede
        // pagar antes de recibir: cobrar no toca el estado de cocina (ver OrdenService#cobroAnticipado).
        try {
            return crearInternal(ordenId, req, actor, !OrdenService.cobroAnticipado(orden));
        } catch (ObjectOptimisticLockingFailureException e) {
            throw new IllegalStateException("La orden se modificó al mismo tiempo, intenta de nuevo");
        }
    }

    @Transactional
    public Cuenta crear(Long ordenId, CuentaCreateRequest req, User actor) {
        try {
            return crearInternal(ordenId, req, actor, false);
        } catch (ObjectOptimisticLockingFailureException e) {
            throw new IllegalStateException("La orden se modificó al mismo tiempo, intenta de nuevo");
        }
    }

    private Cuenta crearInternal(Long ordenId, CuentaCreateRequest req, User actor, boolean exigirEntregados) {
        Orden orden = ordenService.findById(ordenId, actor);
        if (orden.getEstado() == OrdenEstado.PAGADA || orden.getEstado() == OrdenEstado.CANCELADA) {
            throw new IllegalStateException("La orden ya está cerrada");
        }

        Comensal comensalFiltro = null;
        List<PorFacturar> aFacturar = new ArrayList<>();

        switch (req.getTipo()) {
            case TOTAL -> {
                for (OrdenDetalle item : orden.getItems()) {
                    BigDecimal restante = restante(item);
                    if (item.getEstado() != OrdenDetalleEstado.CANCELADO && restante.compareTo(BigDecimal.ZERO) > 0) {
                        aFacturar.add(new PorFacturar(item, restante));
                    }
                }
            }
            case POR_COMENSAL -> {
                if (req.getComensalId() == null) throw new IllegalArgumentException("Debes indicar el comensal");
                comensalFiltro = orden.getComensales().stream()
                        .filter(c -> c.getId().equals(req.getComensalId()))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Comensal no pertenece a esta orden"));
                for (OrdenDetalle item : orden.getItems()) {
                    BigDecimal restante = restante(item);
                    boolean esDeEsteComensal = item.getComensal() != null && item.getComensal().getId().equals(req.getComensalId());
                    if (esDeEsteComensal && item.getEstado() != OrdenDetalleEstado.CANCELADO && restante.compareTo(BigDecimal.ZERO) > 0) {
                        aFacturar.add(new PorFacturar(item, restante));
                    }
                }
            }
            case PERSONALIZADA -> {
                if (req.getItems() == null || req.getItems().isEmpty()) {
                    throw new IllegalArgumentException("Debes seleccionar al menos un producto");
                }
                for (CuentaItemRequest ir : req.getItems()) {
                    OrdenDetalle item = ordenDetalleRepository.findById(ir.getOrdenDetalleId())
                            .orElseThrow(() -> new IllegalArgumentException("Producto de orden no encontrado: " + ir.getOrdenDetalleId()));
                    if (!item.getOrden().getId().equals(ordenId)) {
                        throw new IllegalArgumentException("Ese producto no pertenece a esta orden");
                    }
                    BigDecimal restante = restante(item);
                    if (ir.getCantidad().compareTo(restante) > 0) {
                        throw new IllegalStateException("Cantidad solicitada excede lo disponible para \"" + item.getProductoNombre() + "\"");
                    }
                    aFacturar.add(new PorFacturar(item, ir.getCantidad()));
                }
            }
        }

        if (aFacturar.isEmpty()) {
            throw new IllegalStateException("No hay productos pendientes de pago");
        }
        if (exigirEntregados && Boolean.TRUE.equals(req.getMarcarEntregados())) {
            // Modo rápido: el mesero confirmó que ya está en la mesa; se marca entregado aquí mismo
            // (cocina no siempre alcanza a marcarlo). Queda en la auditoría: qué y en qué estado estaba.
            List<String> marcados = new ArrayList<>();
            for (PorFacturar pf : aFacturar) {
                OrdenDetalle i = pf.item();
                if (Boolean.TRUE.equals(i.getCargoExtra()) || i.getEstado() == OrdenDetalleEstado.ENTREGADO) continue;
                marcados.add(i.getProductoNombre() + " (" + i.getEstado() + ")");
                i.setEstado(OrdenDetalleEstado.ENTREGADO);
                if (i.getEntregadoCocinaAt() == null) i.setEntregadoCocinaAt(java.time.LocalDateTime.now());
                ordenDetalleRepository.save(i);
            }
            if (!marcados.isEmpty()) {
                auditoriaService.log(actor, "ENTREGAR_AL_COBRAR", "Orden", orden.getId(), null, String.join(", ", marcados),
                        "Modo rápido: el mesero confirmó la entrega al generar la cuenta");
            }
        }
        if (exigirEntregados) {
            // Los cargos (envío) no pasan por cocina; todo lo demás debe estar marcado como entregado.
            List<String> sinEntregar = aFacturar.stream()
                    .map(PorFacturar::item)
                    .filter(i -> !Boolean.TRUE.equals(i.getCargoExtra()) && i.getEstado() != OrdenDetalleEstado.ENTREGADO)
                    .map(OrdenDetalle::getProductoNombre)
                    .distinct()
                    .toList();
            if (!sinEntregar.isEmpty()) {
                throw new IllegalStateException("Primero marca como entregado: " + String.join(", ", sinEntregar));
            }
        }

        Cuenta cuenta = new Cuenta();
        cuenta.setOrden(orden);
        cuenta.setTipo(req.getTipo());
        cuenta.setComensal(comensalFiltro);
        cuenta.setCreatedBy(actor);

        BigDecimal total = BigDecimal.ZERO;
        for (PorFacturar pf : aFacturar) {
            OrdenDetalle item = pf.item;
            BigDecimal unitario = item.getSubtotal().divide(item.getCantidad(), 4, RoundingMode.HALF_UP);
            BigDecimal monto = unitario.multiply(pf.cantidad).setScale(2, RoundingMode.HALF_UP);

            item.setCantidadFacturada(item.getCantidadFacturada().add(pf.cantidad));
            ordenDetalleRepository.save(item); // dispara el chequeo de @Version

            CuentaDetalle cd = new CuentaDetalle();
            cd.setCuenta(cuenta);
            cd.setOrdenDetalle(item);
            cd.setCantidad(pf.cantidad);
            cd.setMonto(monto);
            cuenta.getItems().add(cd);
            total = total.add(monto);
        }
        cuenta.setTotal(total);

        Cuenta saved = cuentaRepository.save(cuenta);
        // Folio consecutivo de la tienda (no el id general, que se mezclaba entre tiendas).
        saved.setTicketFolio("C-" + (orden.getTienda() != null ? folioService.siguienteFolioCuenta(orden.getTienda()) : saved.getId()));
        saved = cuentaRepository.save(saved);

        ordenService.marcarPendienteDePago(orden);
        return saved;
    }

    @Transactional
    public void cancelar(Long cuentaId, String motivo, User actor) {
        Cuenta cuenta = bloquear(cuentaId, actor);
        if (cuenta.getEstado() != CuentaEstado.PENDIENTE) {
            throw new IllegalStateException("Solo se puede cancelar una cuenta pendiente (sin pagos)");
        }
        // Con un abono, cancelarla dejaría el dinero en el corte sin venta y los platillos libres
        // para volver a cobrarse.
        if (cuenta.getTotalPagado().signum() > 0) {
            throw new IllegalStateException("Esta cuenta ya tiene pagos: primero un administrador debe cancelarlos, con su motivo");
        }
        for (CuentaDetalle cd : cuenta.getItems()) {
            OrdenDetalle item = cd.getOrdenDetalle();
            item.setCantidadFacturada(item.getCantidadFacturada().subtract(cd.getCantidad()));
            ordenDetalleRepository.save(item);
        }
        cuenta.setEstado(CuentaEstado.CANCELADA);
        cuentaRepository.save(cuenta);
        ordenService.revertirPendienteDePagoSiCorresponde(cuenta.getOrden());
        auditoriaService.log(actor, "CANCELAR_CUENTA", "Cuenta", cuenta.getId(), CuentaEstado.PENDIENTE, CuentaEstado.CANCELADA, motivo);
    }

    private BigDecimal restante(OrdenDetalle item) {
        return item.getCantidad().subtract(item.getCantidadFacturada());
    }

    private record PorFacturar(OrdenDetalle item, BigDecimal cantidad) {
    }
}
