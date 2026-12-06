package com.nexora.restopos.service;

import com.nexora.restopos.dto.ComensalRequest;
import com.nexora.restopos.dto.KitchenOrdenView;
import com.nexora.restopos.dto.OrdenCreateRequest;
import com.nexora.restopos.dto.OrdenItemRequest;
import com.nexora.restopos.dto.OrdenItemUpdateRequest;
import com.nexora.restopos.dto.PublicPedidoRequest;
import com.nexora.restopos.dto.PublicPedidoStatus;
import com.nexora.restopos.model.*;
import com.nexora.restopos.repository.ComensalRepository;
import com.nexora.restopos.repository.CuentaRepository;
import com.nexora.restopos.repository.MesaRepository;
import com.nexora.restopos.repository.ModificadorGrupoRepository;
import com.nexora.restopos.repository.ModificadorOpcionRepository;
import com.nexora.restopos.repository.OrdenDetalleModificadorRepository;
import com.nexora.restopos.repository.OrdenDetalleRepository;
import com.nexora.restopos.repository.OrdenRepository;
import com.nexora.restopos.repository.ProductRepository;
import com.nexora.restopos.repository.TiendaInfoRepository;
import com.nexora.restopos.security.TenantScope;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Ciclo de vida de una {@link Orden}: apertura sobre una {@link Mesa} (o para llevar), captura
 * de {@link OrdenDetalle} y {@link Comensal}es, y cancelación. El cobro (creación de
 * {@link Cuenta}/{@link Pago}) vive en {@link CuentaService}/{@link PagoService}, que llaman de
 * vuelta a {@link #marcarPagadaSiCorresponde} y {@link #marcarPendienteDePago} para mantener el
 * estado de la orden y de su mesa sincronizado con lo que ya se cobró.
 */
@Service
@RequiredArgsConstructor
public class OrdenService {

    private static final LocalDateTime MIN_DATE = LocalDateTime.of(2000, 1, 1, 0, 0);
    private static final LocalDateTime MAX_DATE = LocalDateTime.of(2100, 1, 1, 0, 0);

    private final OrdenRepository ordenRepository;
    private final com.nexora.restopos.repository.UserRepository userRepository;
    private final ComensalRepository comensalRepository;
    private final OrdenDetalleRepository ordenDetalleRepository;
    private final MesaRepository mesaRepository;
    private final com.nexora.restopos.repository.ZonaRepository zonaRepository;
    private final CuentaRepository cuentaRepository;
    private final com.nexora.restopos.repository.PagoRepository pagoRepository;
    private final ProductService productService;
    private final ModificadorGrupoRepository modificadorGrupoRepository;
    private final ModificadorOpcionRepository modificadorOpcionRepository;
    private final OrdenDetalleModificadorRepository ordenDetalleModificadorRepository;
    private final TiendaInfoRepository tiendaInfoRepository;
    private final ProductRepository productRepository;
    private final MenuDiaService menuDiaService;
    private final com.nexora.restopos.repository.ClienteRepository clienteRepository;
    private final com.nexora.restopos.repository.ClienteDirectorioRepository clienteDirectorioRepository;
    private final jakarta.persistence.EntityManager entityManager;
    private final TenantScope tenantScope;
    private final AuditoriaService auditoriaService;
    private final ImageStorageService imageStorageService;
    private final InventarioVentaService inventarioVentaService;
    private final com.nexora.restopos.repository.EntregaEventoRepository entregaEventoRepository;
    private final CostoEnvioService costoEnvioService;
    private final FolioService folioService;

    public Page<Orden> findAll(LocalDateTime from, LocalDateTime to, OrdenEstado estado, Pageable pageable, User actor) {
        LocalDateTime effFrom = from != null ? from : MIN_DATE;
        LocalDateTime effTo = to != null ? to : MAX_DATE;
        return ordenRepository.search(tenantScope.scopeId(actor), effFrom, effTo, estado, pageable);
    }

    /** Meseros activos de la tienda del actor (lista para asignarles la orden). */
    public List<User> meserosDeLaTienda(User actor) {
        Tienda tienda = tenantScope.tiendaForWrite(actor);
        return tienda == null ? List.of() : userRepository.findMeserosActivos(tienda.getId());
    }

    /**
     * A nombre de quién queda una orden: el mesero elegido al abrirla (activo, rol MESERO, de la
     * tienda de la orden) o, si no se eligió, quien la abre. Se fija al abrir y no se cambia después;
     * es el que sale como "Atendió" en el cobro y el ticket.
     */
    private User meseroPara(Long meseroId, Tienda tienda, User actor) {
        if (meseroId == null || meseroId.equals(actor.getId())) return actor;
        User m = userRepository.findById(meseroId)
                .orElseThrow(() -> new IllegalArgumentException("Ese mesero no existe"));
        boolean deLaTienda = tienda != null && m.getTienda() != null && m.getTienda().getId().equals(tienda.getId());
        boolean esMesero = m.getRole() != null && "MESERO".equals(m.getRole().getName());
        if (!deLaTienda || !esMesero || !Boolean.TRUE.equals(m.getIsActive())) {
            throw new IllegalArgumentException("Elige un mesero activo de esta tienda");
        }
        return m;
    }

    /** Órdenes para llevar activas (ver {@link com.nexora.restopos.controller.OrdenController#takeaway}), más antiguas primero. */
    public List<Orden> findActiveTakeaway(User actor) {
        return ordenRepository.findActiveTakeaway(tenantScope.scopeId(actor));
    }

    /**
     * Órdenes activas para la pantalla de Cocina (ver {@link com.nexora.restopos.controller.KitchenController}),
     * más antiguas primero, con sus productos ordenados por cuándo se pidieron (más viejo
     * primero) y sin los cancelados — el cocinero no necesita ver algo que ya no se va a servir.
     * <p>
     * Devuelve un {@link KitchenOrdenView} (no la {@link Orden} tal cual) a propósito: su
     * colección {@code items} tiene {@code orphanRemoval=true}, así que filtrar/ordenar esa
     * lista EN EL SITIO (in-place) le haría creer a Hibernate que esas líneas se
     * desvincularon del padre y las BORRARÍA de la base de datos en el siguiente flush. Armar
     * una lista nueva (vía stream, sin tocar la del entity) evita ese riesgo por completo.
     *
     * @param mesaId filtro opcional por mesa; null incluye todas (para llevar incluido)
     * @param actor  usuario autenticado; acota el resultado a su tienda
     */
    public List<KitchenOrdenView> findActiveForKitchen(Long mesaId, User actor) {
        List<Orden> ordenes = ordenRepository.findActiveForKitchen(tenantScope.scopeId(actor), mesaId);
        return ordenes.stream().map(orden -> KitchenOrdenView.builder()
                .id(orden.getId())
                .mesa(orden.getMesa())
                .mesero(orden.getMesero())
                .openedAt(orden.getOpenedAt())
                .estado(orden.getEstado())
                .items(orden.getItems().stream()
                        .filter(item -> item.getEstado() != OrdenDetalleEstado.CANCELADO)
                        .filter(item -> !Boolean.TRUE.equals(item.getCargoExtra()))
                        .sorted(java.util.Comparator.comparing(OrdenDetalle::getCreatedAt))
                        .toList())
                .build())
                .toList();
    }

    /**
     * Platos que cocina ya le entregó al mesero (ENTREGADO_MESERO) y que él todavía no lleva a
     * la mesa / al cliente, de SUS órdenes activas — alimenta el aviso "platos por recoger" del
     * frontend. Misma vista {@link KitchenOrdenView} (copia nueva, nunca la lista del entity),
     * con los items ya filtrados a solo esos.
     */
    public List<KitchenOrdenView> findPorRecoger(User actor) {
        return ordenRepository.findActiveConPorRecoger(tenantScope.scopeId(actor), actor.getId()).stream()
                .map(orden -> KitchenOrdenView.builder()
                        .id(orden.getId())
                        .mesa(orden.getMesa())
                        .mesero(orden.getMesero())
                        .openedAt(orden.getOpenedAt())
                        .estado(orden.getEstado())
                        .items(orden.getItems().stream()
                                .filter(item -> item.getEstado() == OrdenDetalleEstado.ENTREGADO_MESERO)
                                .sorted(java.util.Comparator.comparing(OrdenDetalle::getCreatedAt))
                                .toList())
                        .build())
                .toList();
    }

    /** Agrega a la orden la línea de cargo "Envío a domicilio" (no recalcula totales). */
    /** Nombre de la línea de envío (sale así en la cuenta y en el ticket). */
    public static final String ENVIO_NOMBRE = "Envío a domicilio";
    public static final String ENVIO_GRATIS_NOMBRE = "Envío a domicilio GRATIS";

    private void agregarCargoEnvio(Orden orden, BigDecimal costo) {
        agregarCargoEnvio(orden, costo, costo.signum() == 0 ? ENVIO_GRATIS_NOMBRE : ENVIO_NOMBRE);
    }

    /** Nombre de la línea de envío con el costo elegido: "Envío a domicilio (Zona norte)". */
    private static String nombreEnvio(com.nexora.restopos.model.CostoEnvio ce) {
        return ENVIO_NOMBRE + " (" + ce.getNombre() + ")";
    }

    private void agregarCargoEnvio(Orden orden, BigDecimal costo, String nombre) {
        OrdenDetalle envio = new OrdenDetalle();
        envio.setOrden(orden);
        envio.setProductoNombre(nombre);
        envio.setCantidad(BigDecimal.ONE);
        envio.setPrecioUnitario(costo);
        envio.setDescuento(BigDecimal.ZERO);
        envio.setSubtotal(costo);
        envio.setEstado(OrdenDetalleEstado.ENTREGADO);
        envio.setCargoExtra(true);
        orden.getItems().add(ordenDetalleRepository.save(envio));
    }

    // ── Pedidos de la página web pública ──────────────────────────────────────────────

    private static final Set<String> TIPOS_ENTREGA = Set.of("RECOGER", "DOMICILIO");
    /** Tipos de una orden sin mesa capturada en caja (ver {@link #abrir}). */
    private static final Set<String> TIPOS_POS = Set.of("PARA_LLEVAR", "COMER_AQUI", "RECOGER", "DOMICILIO");

    /** Texto corto del tipo de una orden sin mesa (ticket, cocina): "Para llevar", "Comer aqui"... */
    public static String etiquetaTipoEntrega(String tipo) {
        if (tipo == null) return "Para llevar";
        return switch (tipo) {
            case "COMER_AQUI" -> "Comer aqui";
            case "RECOGER" -> "Para recoger";
            case "DOMICILIO" -> "A domicilio";
            default -> "Para llevar";
        };
    }
    private static final Set<String> METODOS_PAGO = Set.of("EFECTIVO", "TARJETA", "TRANSFERENCIA");

    /**
     * Crea una orden para llevar a partir de un pedido de la página web (sin sesión, la tienda
     * ya viene resuelta por el slug). Nace con {@code pendienteAceptar=true} y sin mesero:
     * cocina no la ve hasta que alguien del personal la acepta ({@link #aceptarPedidoWeb}).
     * Valida contra la configuración web de la tienda (tipo de entrega y forma de pago
     * habilitados) y que cada producto sea de ESA tienda y se pueda pedir ahora mismo.
     */
    @Transactional
    public Orden crearPedidoWeb(TiendaInfo info, PublicPedidoRequest req) {
        return crearPedidoWeb(info, req, null);
    }

    /** Igual, ligando el pedido a un cliente registrado (para su historial y reseña). */
    @Transactional
    public Orden crearPedidoWeb(TiendaInfo info, PublicPedidoRequest req, Cliente cliente) {
        return crearPedidoWeb(info, req, cliente, null);
    }

    /** Pedido ya creado con esa llave de idempotencia en esta tienda, si existe. */
    public java.util.Optional<Orden> pedidoPorIdempotencia(TiendaInfo info, String key) {
        if (key == null || key.isBlank()) return java.util.Optional.empty();
        return ordenRepository.findByIdempotencyKey(key)
                .filter(o -> o.getTienda() != null && o.getTienda().getId().equals(info.getTienda().getId()));
    }

    /**
     * Igual, con llave de idempotencia: si ya existe un pedido con esa llave se devuelve tal
     * cual (no se crea otro). Dos envíos exactamente simultáneos los frena el índice único de
     * la columna; ver PublicController#crearPedido.
     */
    @Transactional
    public Orden crearPedidoWeb(TiendaInfo info, PublicPedidoRequest req, Cliente cliente, String idempotencyKey) {
        java.util.Optional<Orden> previo = pedidoPorIdempotencia(info, idempotencyKey);
        if (previo.isPresent()) return previo.get();
        Tienda tienda = info.getTienda();
        String tipoEntrega = req.getTipoEntrega().trim().toUpperCase();
        String metodoPago = req.getMetodoPago().trim().toUpperCase();
        if (!TIPOS_ENTREGA.contains(tipoEntrega)) throw new IllegalArgumentException("Tipo de entrega no válido");
        if (!METODOS_PAGO.contains(metodoPago)) throw new IllegalArgumentException("Forma de pago no válida");
        boolean domicilio = "DOMICILIO".equals(tipoEntrega);
        if (domicilio && !Boolean.TRUE.equals(info.getWebDomicilioEnabled())) {
            throw new IllegalArgumentException("Esta tienda no tiene servicio a domicilio por ahora");
        }
        if (!domicilio && !Boolean.TRUE.equals(info.getWebRecogerEnabled())) {
            throw new IllegalArgumentException("Esta tienda no recibe pedidos para recoger por ahora");
        }
        boolean pagoPermitido = switch (metodoPago) {
            case "EFECTIVO" -> Boolean.TRUE.equals(info.getWebPagoEfectivo());
            case "TARJETA" -> Boolean.TRUE.equals(info.getWebPagoTarjeta());
            default -> Boolean.TRUE.equals(info.getWebPagoTransferencia());
        };
        if (!pagoPermitido) throw new IllegalArgumentException("Esa forma de pago no está disponible");
        com.nexora.restopos.util.Direccion.Partes dir = domicilio
                ? com.nexora.restopos.util.Direccion.resolver(req.getCalle(), req.getColonia(), req.getCodigoPostal(), req.getDireccion(), true)
                : null;

        Orden orden = new Orden();
        orden.setTienda(tienda);
        orden.setNumeroComensales(1);
        orden.setNotas(req.getNotas() != null && !req.getNotas().isBlank() ? req.getNotas().trim() : null);
        ponerDireccion(orden, dir);
        orden.setClienteNombre(req.getClienteNombre().trim());
        orden.setClienteTelefono(req.getClienteTelefono().trim());
        orden.setOrigen("WEB");
        orden.setPendienteAceptar(true);
        orden.setMetodoPago(metodoPago);
        orden.setTipoEntrega(tipoEntrega);
        orden.setTrackingToken(nuevoTrackingToken());
        orden.setIdempotencyKey(idempotencyKey != null && !idempotencyKey.isBlank() ? idempotencyKey : null);
        orden.setCliente(cliente);
        orden.setNumero(folioService.siguienteNumeroOrden(tienda));
        orden.setEstado(OrdenEstado.ABIERTA);
        Orden saved = ordenRepository.save(orden);

        Comensal comensal = new Comensal();
        comensal.setOrden(saved);
        comensal.setNumero(1);
        comensalRepository.save(comensal);

        for (PublicPedidoRequest.Item it : req.getItems()) {
            Product producto = productRepository.findById(it.getProductoId())
                    .filter(p -> p.getTienda() != null && p.getTienda().getId().equals(tienda.getId()))
                    .orElseThrow(() -> new IllegalArgumentException("Un producto de tu pedido ya no existe"));
            boolean categoriaOk = producto.getCategory() == null
                    || (Boolean.TRUE.equals(producto.getCategory().getIsActive()) && producto.getCategory().isAvailableNow());
            if (!Boolean.TRUE.equals(producto.getIsActive()) || !Boolean.TRUE.equals(producto.getDisponible()) || !categoriaOk
                    || !menuDiaService.enMenuHoy(producto)) {
                throw new IllegalArgumentException("\"" + producto.getName() + "\" no está disponible en este momento");
            }
            String obs = it.getObservaciones() != null && !it.getObservaciones().isBlank() ? it.getObservaciones().trim() : null;
            crearLinea(saved, producto, null, BigDecimal.valueOf(it.getCantidad()), BigDecimal.ZERO, obs, it.getModificadorOpcionIds(), false, null);
        }

        if (domicilio) {
            BigDecimal costo = costoEnvioDomicilio(tienda);
            if (costo != null) agregarCargoEnvio(saved, costo);
        }
        recomputeTotals(saved);
        // Efectivo: "¿con cuánto pagas?" tiene que cubrir el total (el repartidor lleva el cambio).
        if ("EFECTIVO".equals(metodoPago) && req.getPagaCon() != null && req.getPagaCon().signum() > 0) {
            if (req.getPagaCon().compareTo(saved.getTotal()) < 0) {
                throw new IllegalArgumentException(String.format("El monto con el que pagas no cubre el total ($%,.2f)", saved.getTotal()));
            }
            saved.setPagaCon(req.getPagaCon().setScale(2, java.math.RoundingMode.HALF_UP));
        }
        return ordenRepository.save(saved);
    }

    /**
     * Pedido anticipado de una reservación (página web): nace "en espera" (pendienteAceptar,
     * tipo RESERVACION) — no sale en cocina, ni en pedidos por aceptar, ni en Para llevar —
     * hasta que el personal marca que llegaron (ver {@link #activarPreorden}). Si ya hay uno en
     * espera, lo nuevo se agrega a ese mismo. Se paga en el restaurante, como cualquier mesa.
     */
    @Transactional
    public Orden preordenReservacion(Reservacion r, List<PublicPedidoRequest.Item> items, String notas) {
        Orden orden = r.getPreorden();
        if (orden == null || orden.getEstado() == OrdenEstado.CANCELADA) {
            orden = new Orden();
            orden.setTienda(r.getTienda());
            orden.setNumeroComensales(r.getPersonas());
            orden.setClienteNombre(r.getNombre());
            orden.setClienteTelefono(r.getTelefono());
            orden.setOrigen("WEB");
            orden.setPendienteAceptar(true);
            orden.setTipoEntrega("RESERVACION");
            orden.setTrackingToken(nuevoTrackingToken());
            orden.setEstado(OrdenEstado.ABIERTA);
            orden.setNumero(folioService.siguienteNumeroOrden(r.getTienda()));
            orden = ordenRepository.save(orden);
            Comensal comensal = new Comensal();
            comensal.setOrden(orden);
            comensal.setNumero(1);
            comensalRepository.save(comensal);
        } else if (!Boolean.TRUE.equals(orden.getPendienteAceptar())) {
            throw new IllegalStateException("Tu pedido ya está en cocina; lo demás pídeselo a tu mesero");
        }
        if (notas != null && !notas.isBlank()) {
            orden.setNotas(orden.getNotas() == null ? notas.trim() : orden.getNotas() + " · " + notas.trim());
        }
        Tienda tienda = r.getTienda();
        for (PublicPedidoRequest.Item it : items) {
            Product producto = productRepository.findById(it.getProductoId())
                    .filter(p -> p.getTienda() != null && p.getTienda().getId().equals(tienda.getId()))
                    .orElseThrow(() -> new IllegalArgumentException("Un producto de tu pedido ya no existe"));
            if (!Boolean.TRUE.equals(producto.getIsActive()) || !Boolean.TRUE.equals(producto.getDisponible())
                    || (producto.getCategory() != null && !Boolean.TRUE.equals(producto.getCategory().getIsActive()))
                    || !menuDiaService.enMenuHoy(producto)) {
                throw new IllegalArgumentException("\"" + producto.getName() + "\" no está disponible");
            }
            String obs = it.getObservaciones() != null && !it.getObservaciones().isBlank() ? it.getObservaciones().trim() : null;
            crearLinea(orden, producto, null, BigDecimal.valueOf(it.getCantidad()), BigDecimal.ZERO, obs, it.getModificadorOpcionIds(), false, null);
        }
        recomputeTotals(orden);
        return ordenRepository.save(orden);
    }

    /**
     * Llegaron los de la reservación: su pedido anticipado se abre en la mesa (a nombre de quien
     * marcó la llegada) y entra a cocina con la hora de llegada como hora de apertura.
     */
    @Transactional
    public Orden activarPreorden(Orden orden, Mesa mesa, int personas, User actor) {
        if (mesa.getEstado() != MesaEstado.DISPONIBLE && mesa.getEstado() != MesaEstado.RESERVADA) {
            throw new IllegalStateException("La mesa " + mesa.getNumero() + " está ocupada; asigna otra mesa a la reservación");
        }
        orden.setMesa(mesa);
        orden.setMesero(actor);
        orden.setTipoEntrega(null);
        orden.setPendienteAceptar(false);
        orden.setOpenedAt(LocalDateTime.now());
        int actuales = comensalRepository.findByOrdenIdOrderByNumeroAsc(orden.getId()).size();
        for (int i = actuales + 1; i <= personas; i++) {
            Comensal c = new Comensal();
            c.setOrden(orden);
            c.setNumero(i);
            comensalRepository.save(c);
        }
        orden.setNumeroComensales(Math.max(personas, actuales));
        boolean platillos = orden.getItems().stream()
                .anyMatch(i -> !Boolean.TRUE.equals(i.getCargoExtra()) && i.getEstado() != OrdenDetalleEstado.CANCELADO);
        if (platillos && orden.getEstado() == OrdenEstado.ABIERTA) orden.setEstado(OrdenEstado.EN_PROCESO);
        Orden saved = ordenRepository.save(orden);
        mesa.setEstado(MesaEstado.OCUPADA);
        mesa.setOrdenActiva(saved);
        mesaRepository.save(mesa);
        auditoriaService.log(actor, "LLEGO_RESERVACION", "Orden", saved.getId(), null, "Mesa " + mesa.getNumero(), null);
        return saved;
    }

    /** Cancela un pedido anticipado que sigue en espera (lo vendido regresa al inventario). */
    @Transactional
    public void cancelarPreorden(Orden orden, String motivo, User actor) {
        for (OrdenDetalle item : orden.getItems()) {
            if (item.getEstado() != OrdenDetalleEstado.CANCELADO) {
                inventarioVentaService.devolver(item, item.getCantidad(), actor, "Pedido de reservación cancelado");
            }
        }
        orden.setEstado(OrdenEstado.CANCELADA);
        orden.setCancelledBy(actor);
        orden.setCancelledAt(LocalDateTime.now());
        orden.setMotivoCancelacion(motivo);
        ordenRepository.save(orden);
    }

    /** Dirección de entrega en partes + completa (null = sin dirección, p. ej. para recoger). */
    private static void ponerDireccion(Orden orden, com.nexora.restopos.util.Direccion.Partes d) {
        orden.setDireccion(d != null ? d.completa() : null);
        orden.setCalle(d != null ? d.calle() : null);
        orden.setColonia(d != null ? d.colonia() : null);
        orden.setCodigoPostal(d != null ? d.codigoPostal() : null);
    }

    /** Últimos 10 dígitos de un teléfono (para comparar sin lada, espacios ni guiones), o "" si tiene menos de 7. */
    private static String telefonoClave(String telefono) {
        String d = telefono == null ? "" : telefono.replaceAll("\\D", "");
        if (d.length() < 7) return "";
        return d.length() > 10 ? d.substring(d.length() - 10) : d;
    }

    /** Cliente registrado activo de la tienda: por id (debe ser de la tienda) o, si no, por teléfono. */
    private Cliente clienteDelPedido(Long clienteId, Tienda tienda, String telefono) {
        if (tienda == null) return null;
        if (clienteId != null) {
            return clienteRepository.findById(clienteId)
                    .filter(c -> c.getTienda() != null && c.getTienda().getId().equals(tienda.getId()) && Boolean.TRUE.equals(c.getIsActive()))
                    .orElseThrow(() -> new IllegalArgumentException("Ese cliente no es de esta tienda"));
        }
        String clave = telefonoClave(telefono);
        if (clave.isEmpty()) return null;
        return clienteRepository.findAllByTiendaIdAndIsActiveTrue(tienda.getId()).stream()
                .filter(c -> clave.equals(telefonoClave(c.getTelefono())))
                .findFirst().orElse(null);
    }

    /**
     * Actualiza (o crea) la ficha del cliente en el directorio de la tienda con los datos del
     * pedido: nombre, teléfono y, si es a domicilio, la dirección. Así la siguiente búsqueda trae
     * lo más reciente (si cambió de número o se mudó). No guarda historial.
     * <p>
     * La ficha es la elegida al autocompletar ({@code directorioId}) o, si no, la de ese teléfono.
     * Sin ficha elegida y sin teléfono (para llevar solo con nombre) no se guarda nada. Si el
     * teléfono nuevo ya era de otra ficha, se juntan en la elegida (mismo teléfono = misma persona).
     *
     * @return la ficha, para ligarle el pedido por su id (o null si no se guardó)
     */
    private com.nexora.restopos.model.ClienteDirectorio guardarEnDirectorio(Tienda tienda, Long directorioId, String nombre, String telefono,
                                     com.nexora.restopos.util.Direccion.Partes dir) {
        if (tienda == null || nombre == null || nombre.isBlank()) return null;
        String clave = telefonoClave(telefono);
        com.nexora.restopos.model.ClienteDirectorio ficha = directorioId == null ? null
                : clienteDirectorioRepository.findById(directorioId)
                        .filter(c -> c.getTienda().getId().equals(tienda.getId())).orElse(null);
        com.nexora.restopos.model.ClienteDirectorio delTelefono = clave.isEmpty() ? null
                : clienteDirectorioRepository.findByTiendaIdAndTelefonoClave(tienda.getId(), clave).orElse(null);
        if (ficha == null) {
            ficha = delTelefono;
        } else if (delTelefono != null && !delTelefono.getId().equals(ficha.getId())) {
            // Se juntan: la ficha elegida se queda también con los pedidos de la otra.
            ordenRepository.moverDeDirectorio(delTelefono, ficha);
            clienteDirectorioRepository.delete(delTelefono);
            clienteDirectorioRepository.flush();
        }
        if (ficha == null) {
            if (clave.isEmpty()) return null;
            ficha = com.nexora.restopos.model.ClienteDirectorio.builder().tienda(tienda).build();
        }
        ficha.setNombre(nombre.trim());
        if (!clave.isEmpty()) {
            ficha.setTelefono(telefono.trim());
            ficha.setTelefonoClave(clave);
        }
        if (dir != null && dir.completa() != null) {
            ficha.setCalle(dir.calle());
            ficha.setColonia(dir.colonia());
            ficha.setCodigoPostal(dir.codigoPostal());
            ficha.setDireccion(dir.completa());
        }
        ficha.setUltimoPedidoAt(LocalDateTime.now());
        return clienteDirectorioRepository.save(ficha);
    }

    /**
     * Sugerencias para autocompletar el cliente al capturar un pedido: busca por teléfono (4+
     * dígitos) o por nombre (3+ letras) en el directorio de clientes de la tienda (una ficha por
     * persona, con sus datos más recientes) y en los clientes con cuenta web que aún no están en
     * él. Máximo 8, los que pidieron más reciente primero.
     */
    public List<com.nexora.restopos.dto.ClienteSugerido> sugerirClientes(String q, User actor) {
        Tienda tienda = tenantScope.tiendaForWrite(actor);
        String texto = q == null ? "" : q.trim();
        if (tienda == null || texto.isEmpty()) return List.of();
        String digitos = texto.replaceAll("\\D", "");
        if (digitos.length() > 10) digitos = digitos.substring(digitos.length() - 10);
        boolean tieneLetras = texto.chars().anyMatch(Character::isLetter);
        String porTel = !tieneLetras && digitos.length() >= 4 ? digitos : "";
        String porNombre = tieneLetras && texto.length() >= 3 ? texto.toLowerCase() : "";
        if (porTel.isEmpty() && porNombre.isEmpty()) return List.of();

        List<Cliente> registrados = clienteRepository.findAllByTiendaIdAndIsActiveTrue(tienda.getId());
        java.util.List<com.nexora.restopos.dto.ClienteSugerido> out = new java.util.ArrayList<>();
        java.util.Set<String> claves = new java.util.HashSet<>();
        var fichas = clienteDirectorioRepository.buscar(tienda.getId(), porTel, porNombre,
                org.springframework.data.domain.PageRequest.of(0, 8));
        // Pedidos de cada ficha: los ligados a su id (no por teléfono ni nombre).
        java.util.Map<Long, Long> pedidos = new java.util.HashMap<>();
        if (!fichas.isEmpty()) {
            for (Object[] r : ordenRepository.contarPorDirectorio(fichas.stream().map(f -> f.getId()).toList())) {
                pedidos.put((Long) r[0], (Long) r[1]);
            }
        }
        for (var c : fichas) {
            claves.add(c.getTelefonoClave());
            Long cuenta = registrados.stream().filter(r -> c.getTelefonoClave().equals(telefonoClave(r.getTelefono())))
                    .map(Cliente::getId).findFirst().orElse(null);
            out.add(new com.nexora.restopos.dto.ClienteSugerido(c.getId(), cuenta, c.getNombre(), c.getTelefono(),
                    c.getCalle(), c.getColonia(), c.getCodigoPostal(), c.getDireccion(),
                    pedidos.getOrDefault(c.getId(), 0L).intValue()));
        }
        // Con cuenta web pero que todavía no han pedido en caja.
        for (Cliente r : registrados) {
            if (out.size() >= 8) break;
            String clave = telefonoClave(r.getTelefono());
            if (!clave.isEmpty() && !claves.add(clave)) continue;
            boolean coincide = (!porTel.isEmpty() && clave.contains(porTel))
                    || (!porNombre.isEmpty() && r.getNombre() != null && r.getNombre().toLowerCase().contains(porNombre));
            if (coincide) {
                out.add(new com.nexora.restopos.dto.ClienteSugerido(null, r.getId(), r.getNombre(), r.getTelefono(),
                        r.getCalle(), r.getColonia(), r.getCodigoPostal(), r.getDireccion(), 0));
            }
        }
        return out;
    }

    /** Pedidos web de la tienda del actor que nadie ha aceptado ni rechazado todavía. */
    public List<Orden> findPedidosWebPorAceptar(User actor) {
        return ordenRepository.findPedidosWebPorAceptar(tenantScope.scopeId(actor));
    }

    /**
     * El personal acepta un pedido web: queda a su nombre (mesero) y a partir de aquí cocina
     * ya lo ve. Rechazarlo es simplemente cancelarlo con motivo ({@link #cancelar}).
     */
    @Transactional
    public Orden aceptarPedidoWeb(Long ordenId, User actor) {
        Orden orden = findById(ordenId, actor);
        if (orden.getEstado() == OrdenEstado.CANCELADA) throw new IllegalStateException("Este pedido ya fue rechazado");
        if (!Boolean.TRUE.equals(orden.getPendienteAceptar())) throw new IllegalStateException("Este pedido ya fue aceptado");
        orden.setPendienteAceptar(false);
        orden.setMesero(actor);
        boolean tienePlatillos = orden.getItems().stream()
                .anyMatch(i -> !Boolean.TRUE.equals(i.getCargoExtra()) && i.getEstado() != OrdenDetalleEstado.CANCELADO);
        if (tienePlatillos && orden.getEstado() == OrdenEstado.ABIERTA) orden.setEstado(OrdenEstado.EN_PROCESO);
        Orden saved = ordenRepository.save(orden);
        auditoriaService.log(actor, "ACEPTAR_PEDIDO_WEB", "Orden", saved.getId(), null, null, null);
        return saved;
    }

    /**
     * Rechaza un pedido de la página web. Solo mientras siga por aceptar: si otra persona ya lo
     * aceptó (p. ej. la caja y un mesero tocaron al mismo tiempo) se avisa y no se cancela.
     * Para cancelar uno ya aceptado está "Cancelar orden" (#cancelar), con su motivo.
     */
    @Transactional
    public void rechazarPedidoWeb(Long ordenId, String motivo, User actor) {
        Orden orden = findById(ordenId, actor);
        if (orden.getEstado() == OrdenEstado.CANCELADA) throw new IllegalStateException("Este pedido ya fue rechazado");
        if (!Boolean.TRUE.equals(orden.getPendienteAceptar())) {
            throw new IllegalStateException("Este pedido ya lo aceptó " + (orden.getMesero() != null ? orden.getMesero().getName() : "otra persona")
                    + "; ya no se puede rechazar. Si de verdad no se puede atender, ábrelo y cancela la orden");
        }
        cancelar(ordenId, motivo, actor);
    }

    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

    /** 32 bytes aleatorios en base64url (43 caracteres): imposible de adivinar por fuerza bruta. */
    private static String nuevoTrackingToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * Estado de un pedido web para el cliente que lo hizo, buscado por su código de seguimiento
     * aleatorio (no por id, que es consecutivo y se podría adivinar). Debe ser de ESA tienda.
     */
    public PublicPedidoStatus estadoPedidoWeb(TiendaInfo info, String trackingToken) {
        Orden orden = (trackingToken == null || trackingToken.isBlank()
                ? java.util.Optional.<Orden>empty()
                : ordenRepository.findByTrackingToken(trackingToken.trim()))
                .filter(o -> o.getTienda() != null && o.getTienda().getId().equals(info.getTienda().getId()))
                .filter(o -> "WEB".equals(o.getOrigen()))
                .orElseThrow(() -> new IllegalArgumentException("Pedido no encontrado"));
        return estadoParaCliente(orden);
    }

    /** Vista del pedido para el cliente (seguimiento por código o historial del registrado). */
    public PublicPedidoStatus estadoParaCliente(Orden orden) {
        List<OrdenDetalle> activos = orden.getItems().stream()
                .filter(i -> i.getEstado() != OrdenDetalleEstado.CANCELADO)
                .toList();
        boolean domicilio = "DOMICILIO".equals(orden.getTipoEntrega());
        // ¿Cocina ya terminó todos los platillos?
        boolean todoListo = activos.stream()
                .filter(i -> !Boolean.TRUE.equals(i.getCargoExtra()))
                .allMatch(i -> i.getEstado() == OrdenDetalleEstado.LISTO
                        || i.getEstado() == OrdenDetalleEstado.ENTREGADO_MESERO
                        || i.getEstado() == OrdenDetalleEstado.ENTREGADO);
        String estado;
        if (orden.getEstado() == OrdenEstado.CANCELADA) estado = "RECHAZADO";
        else if (Boolean.TRUE.equals(orden.getPendienteAceptar())) estado = "RECIBIDO";
        // A domicilio cuenta como entregado cuando el repartidor lo marca (puede pagarse antes);
        // para recoger, cuando se cobra en caja.
        else if (domicilio && orden.getEntregadaAt() != null) estado = "ENTREGADO";
        // "En camino" solo cuando el repartidor marcó "Voy en camino" (que exige que el
        // restaurante ya se lo haya entregado). Tomarlo ("Lo llevo yo") no cambia nada para el cliente.
        else if (domicilio && orden.getEnCaminoAt() != null) estado = "EN_CAMINO";
        else if (!domicilio && orden.getEstado() == OrdenEstado.PAGADA) estado = "ENTREGADO";
        else estado = todoListo ? "LISTO" : "ACEPTADO";
        List<PublicPedidoStatus.Linea> lineas = activos.stream()
                .sorted(java.util.Comparator.comparing(OrdenDetalle::getCreatedAt,
                        java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
                .map(i -> new PublicPedidoStatus.Linea(i.getId(), i.getProductoNombre(), i.getCantidad(), i.getSubtotal(),
                        com.nexora.restopos.util.ModsAgrupados.agrupar(i.getModificadores()).stream()
                                .map(m -> m.grupoNombre() + ": " + m.nombreConCantidad()
                                // El cliente ve cuánto le costó cada extra (el subtotal de la línea ya lo incluye).
                                + (m.precioExtra().signum() > 0 ? String.format(" (+$%,.2f)", m.total()) : "")).toList()))
                .toList();
        LocalDateTime entregadoEn = "ENTREGADO".equals(estado) ? momentoEntrega(orden) : null;
        LocalDateTime reportarHasta = entregadoEn != null ? entregadoEn.plusHours(HORAS_PARA_REPORTAR) : null;
        // Las órdenes de mesa no usan el reporte de entrega ni la reseña web: se opinan por
        // cuenta (OpinionService), desde el QR del ticket o desde "Mis pedidos".
        boolean enMesa = orden.getMesa() != null;
        boolean puedeReportar = !enMesa && reportarHasta != null && orden.getReporteTipo() == null
                && LocalDateTime.now().isBefore(reportarHasta);
        return new PublicPedidoStatus(orden.getId(), estado, enMesa ? "MESA" : orden.getTipoEntrega(), orden.getMetodoPago(),
                orden.getTotal(), orden.getOpenedAt(),
                "RECHAZADO".equals(estado) ? orden.getMotivoCancelacion() : null, lineas,
                orden.getResenaEstrellas(), orden.getResenaComentario(),
                entregadoEn, orden.getReporteTipo(), orden.getReporteProductos(), orden.getReporteComentario(),
                enMesa ? null : reportarHasta, puedeReportar, enMesa ? orden.getMesa().getNumero() : null,
                costoEnvio(orden), orden.getComprobantePath() != null, orden.getTransferenciaIncluyeEnvio(), orden.getPagaCon(),
                // Lo soltó un repartidor y nadie lo ha retomado: el cliente ve "buscando otro repartidor".
                domicilio && orden.getRepartidor() == null && !"ENTREGADO".equals(estado) && !"RECHAZADO".equals(estado)
                        && orden.getId() != null && entregaEventoRepository.existsByOrdenIdAndTipo(orden.getId(), "SOLTADO"),
                orden.numeroVisible());
    }

    /** Suma de los cargos de envío (no cancelados) del pedido; cero si no tiene. */
    public static BigDecimal costoEnvio(Orden orden) {
        return orden.getItems().stream()
                .filter(i -> Boolean.TRUE.equals(i.getCargoExtra()) && i.getEstado() != OrdenDetalleEstado.CANCELADO)
                .map(OrdenDetalle::getSubtotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * El cliente sube (o reemplaza) la foto del comprobante de su transferencia desde el
     * seguimiento del pedido, y dice si la transferencia incluye el costo de envío. Solo para
     * pedidos web a domicilio que eligieron pagar por transferencia, aún sin entregar ni pagar.
     */
    @Transactional
    public PublicPedidoStatus subirComprobanteWeb(TiendaInfo info, String trackingToken,
                                                  org.springframework.web.multipart.MultipartFile file, boolean incluyeEnvio) {
        Orden orden = ordenRepository.findByTrackingToken(trackingToken == null ? "" : trackingToken.trim())
                .filter(o -> o.getTienda() != null && o.getTienda().getId().equals(info.getTienda().getId()))
                .filter(o -> "WEB".equals(o.getOrigen()))
                .orElseThrow(() -> new IllegalArgumentException("Pedido no encontrado"));
        return subirComprobante(orden, file, incluyeEnvio);
    }

    /** Lo mismo que {@link #subirComprobanteWeb}, desde "Mis pedidos" del cliente registrado (pedido propio). */
    @Transactional
    public PublicPedidoStatus subirComprobanteCliente(TiendaInfo info, Cliente cliente, Long ordenId,
                                                      org.springframework.web.multipart.MultipartFile file, boolean incluyeEnvio) {
        Orden orden = ordenRepository.findById(ordenId)
                .filter(o -> o.getCliente() != null && o.getCliente().getId().equals(cliente.getId()))
                .filter(o -> o.getTienda() != null && o.getTienda().getId().equals(info.getTienda().getId()))
                .orElseThrow(() -> new IllegalArgumentException("Pedido no encontrado"));
        return subirComprobante(orden, file, incluyeEnvio);
    }

    /**
     * Foto del comprobante de transferencia de una orden, para el personal de la tienda (el
     * acceso por sección/rol lo valida el controlador; aquí, que la orden sea de su tienda).
     */
    public java.nio.file.Path archivoComprobante(Long ordenId, User actor) {
        Orden orden = findById(ordenId, actor);
        java.nio.file.Path archivo = imageStorageService.leerPrivado(orden.getComprobantePath());
        if (archivo == null) throw new IllegalArgumentException("Este pedido no tiene comprobante");
        return archivo;
    }

    private PublicPedidoStatus subirComprobante(Orden orden, org.springframework.web.multipart.MultipartFile file, boolean incluyeEnvio) {
        // A domicilio o para recoger (así la caja ya lo tiene validado cuando llega el cliente).
        if (!"TRANSFERENCIA".equals(orden.getMetodoPago()) || orden.getMesa() != null
                || !("DOMICILIO".equals(orden.getTipoEntrega()) || "RECOGER".equals(orden.getTipoEntrega()))) {
            throw new IllegalStateException("Este pedido no se paga por transferencia");
        }
        if (orden.getEstado() == OrdenEstado.CANCELADA) throw new IllegalStateException("Este pedido fue cancelado");
        if (orden.getEstado() == OrdenEstado.PAGADA || orden.getEntregadaAt() != null) {
            throw new IllegalStateException("Este pedido ya se pagó o se entregó");
        }
        // Carpeta privada: el comprobante solo lo ve el personal con sesión (ver archivoComprobante).
        String ruta = imageStorageService.guardarPrivado(file, "comprobantes", "orden-" + orden.getId(), "El comprobante");
        imageStorageService.borrarPrivado(orden.getComprobantePath());
        orden.setComprobantePath(ruta);
        orden.setComprobanteAt(LocalDateTime.now());
        orden.setTransferenciaIncluyeEnvio(incluyeEnvio || costoEnvio(orden).signum() == 0);
        return estadoParaCliente(ordenRepository.save(orden));
    }

    /** Plazo para que el cliente reporte cómo llegó su pedido, contado desde la entrega. */
    public static final int HORAS_PARA_REPORTAR = 24;

    /**
     * Cuándo recibió el cliente su pedido: a domicilio, cuando el repartidor lo marcó entregado;
     * para recoger, cuando se cobró en caja (cierre de la orden).
     */
    public static LocalDateTime momentoEntrega(Orden orden) {
        if (orden.getEntregadaAt() != null) return orden.getEntregadaAt();
        return orden.getClosedAt();
    }

    /** Costo de envío a domicilio configurado por el admin de la tienda, o null si no cobra envío. */
    public BigDecimal costoEnvioDomicilio(User actor) {
        return costoEnvioDomicilio(tenantScope.tiendaForWrite(actor));
    }

    /** El costo de envío predeterminado de la tienda (lo que cobra la página web), o null si no cobra envío. */
    private BigDecimal costoEnvioDomicilio(Tienda tienda) {
        BigDecimal c = costoEnvioService.predeterminado(tienda);
        return c != null && c.signum() > 0 ? c : null;
    }

    /**
     * Vista "Ya entregados" de Cocina: lo que cocina entregó HOY (aunque la orden ya se haya
     * cobrado), solo esos productos, de lo más reciente a lo más viejo.
     */
    @Transactional(readOnly = true)
    public List<KitchenOrdenView> findEntregadosHoy(User actor) {
        LocalDateTime desde = java.time.LocalDate.now().atStartOfDay();
        LocalDateTime hasta = desde.plusDays(1);
        java.util.function.Predicate<OrdenDetalle> deHoy = i -> {
            if (Boolean.TRUE.equals(i.getCargoExtra())) return false;
            if (i.getEstado() != OrdenDetalleEstado.ENTREGADO_MESERO && i.getEstado() != OrdenDetalleEstado.ENTREGADO) return false;
            LocalDateTime t = i.getEntregadoCocinaAt() != null ? i.getEntregadoCocinaAt() : i.getOrden().getOpenedAt();
            return t != null && !t.isBefore(desde) && t.isBefore(hasta);
        };
        java.util.function.Function<OrdenDetalle, LocalDateTime> horaEntrega =
                i -> i.getEntregadoCocinaAt() != null ? i.getEntregadoCocinaAt() : i.getOrden().getOpenedAt();
        return ordenRepository.findConEntregadosCocinaEntre(tenantScope.scopeId(actor), desde, hasta).stream()
                .map(orden -> KitchenOrdenView.builder()
                        .id(orden.getId())
                        .mesa(orden.getMesa())
                        .mesero(orden.getMesero())
                        .openedAt(orden.getOpenedAt())
                        .estado(orden.getEstado())
                        .items(orden.getItems().stream()
                                .filter(deHoy)
                                .sorted(java.util.Comparator.comparing(horaEntrega).reversed())
                                .toList())
                        .build())
                .filter(v -> !v.getItems().isEmpty())
                .sorted(java.util.Comparator.comparing((KitchenOrdenView v) -> horaEntrega.apply(v.getItems().get(0))).reversed())
                .toList();
    }

    /**
     * El mesero liga la orden a un cliente registrado de la página web, buscándolo por su
     * correo o su teléfono: así la visita aparece en su "Mis pedidos" y puede opinar desde ahí.
     */
    @Transactional
    public Orden vincularCliente(Long ordenId, String busqueda, User actor) {
        Orden orden = findById(ordenId, actor);
        if ("WEB".equals(orden.getOrigen())) throw new IllegalStateException("Los pedidos web ya tienen su cliente");
        String q = busqueda.trim();
        String digitos = q.replaceAll("\\D", "");
        Long tiendaId = orden.getTienda().getId();
        Cliente cliente = (q.contains("@")
                ? clienteRepository.findByTiendaIdAndEmailIgnoreCase(tiendaId, q).filter(c -> Boolean.TRUE.equals(c.getIsActive()))
                : clienteRepository.findAllByTiendaIdAndIsActiveTrue(tiendaId).stream()
                        .filter(c -> digitos.length() >= 10 && c.getTelefono().replaceAll("\\D", "").endsWith(digitos.substring(digitos.length() - 10)))
                        .findFirst())
                .orElseThrow(() -> new IllegalArgumentException("No hay ningún cliente registrado con ese " + (q.contains("@") ? "correo" : "teléfono")));
        orden.setCliente(cliente);
        Orden saved = ordenRepository.save(orden);
        auditoriaService.log(actor, "VINCULAR_CLIENTE_ORDEN", "Orden", saved.getId(), null, cliente.getEmail(), null);
        return saved;
    }

    @Transactional
    public Orden desvincularCliente(Long ordenId, User actor) {
        Orden orden = findById(ordenId, actor);
        if ("WEB".equals(orden.getOrigen())) throw new IllegalStateException("No se puede quitar el cliente de un pedido web");
        orden.setCliente(null);
        return ordenRepository.save(orden);
    }

    public Orden findById(Long id) {
        return ordenRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Orden no encontrada: " + id));
    }

    public Orden findById(Long id, User actor) {
        Orden o = findById(id);
        Long scope = tenantScope.scopeId(actor);
        if (scope != null && (o.getTienda() == null || !scope.equals(o.getTienda().getId()))) {
            throw new IllegalArgumentException("Orden no encontrada: " + id);
        }
        return o;
    }

    /**
     * Abre una <b>mesa temporal</b> con su orden, para cuando ya no queda ninguna mesa libre:
     * se crea una mesa "Temporal N" (el número más bajo que no esté en uso en ese momento) en la
     * zona indicada, sin límite de lugares, y se abre la orden sobre ella. Al liberarse (cobrar,
     * cancelar, mover o separar) la mesa se da de baja sola; en Ventas sigue apareciendo con su
     * nombre ("Mesa Temporal 1").
     *
     * @throws IllegalStateException si todavía hay alguna mesa normal libre
     */
    @Transactional
    public Orden abrirMesaTemporal(OrdenCreateRequest req, User actor) {
        Tienda tienda = tenantScope.tiendaForWrite(actor);
        if (tienda == null) throw new IllegalStateException("Elige una tienda para poder abrir una mesa");
        List<Mesa> activas = mesaRepository.findAllForTienda(tienda.getId());
        boolean hayLibre = activas.stream()
                .anyMatch(m -> !Boolean.TRUE.equals(m.getTemporal()) && m.getOrdenActiva() == null && m.getEstado() == MesaEstado.DISPONIBLE);
        if (hayLibre) throw new IllegalStateException("Todavía hay mesas libres: abre una de ellas");
        Zona zona = req.getZonaId() != null
                ? zonaRepository.findById(req.getZonaId())
                        .filter(z -> z.getTienda() != null && z.getTienda().getId().equals(tienda.getId()))
                        .orElseThrow(() -> new IllegalArgumentException("Zona no encontrada"))
                : zonaRepository.findFirstByTiendaIdAndIsActiveTrueOrderByNombreAsc(tienda.getId()).orElse(null);
        java.util.Set<String> enUso = activas.stream().map(Mesa::getNumero).collect(Collectors.toSet());
        int n = 1;
        while (enUso.contains("Temporal " + n)) n++;
        Mesa mesa = mesaRepository.save(Mesa.builder()
                .numero("Temporal " + n)
                .temporal(true)
                .reservable(false)
                .zona(zona)
                .tienda(tienda)
                .estado(MesaEstado.DISPONIBLE)
                .createdBy(actor)
                .build());
        req.setMesaId(mesa.getId());
        req.setTipoEntrega(null);
        Orden orden = abrir(req, actor);
        auditoriaService.log(actor, "MESA_TEMPORAL", "Orden", orden.getId(), null, mesa.getNumero(), "Todas las mesas ocupadas");
        return orden;
    }

    /**
     * Deja una mesa libre. Si es temporal, además se da de baja: ya no hace falta y no debe
     * quedarse en el plano (la fila se conserva para el historial de ventas).
     */
    private void dejarLibre(Mesa mesa) {
        mesa.setEstado(MesaEstado.DISPONIBLE);
        mesa.setOrdenActiva(null);
        if (Boolean.TRUE.equals(mesa.getTemporal())) {
            mesa.setIsActive(false);
            mesa.setDeletedAt(LocalDateTime.now());
        }
        mesaRepository.save(mesa);
    }

    @Transactional
    public Orden abrir(OrdenCreateRequest req, User actor) {
        Mesa mesa = null;
        if (req.getMesaId() != null) {
            mesa = mesaRepository.findById(req.getMesaId())
                    .orElseThrow(() -> new IllegalArgumentException("Mesa no encontrada: " + req.getMesaId()));
            if (mesa.getEstado() != MesaEstado.DISPONIBLE && mesa.getEstado() != MesaEstado.RESERVADA) {
                throw new IllegalStateException("La mesa no está disponible");
            }
            validarCupo(List.of(mesa), req.getNumeroComensales() != null ? req.getNumeroComensales() : 1, "no caben");
        }

        // tiendaForWrite (no actor.getTienda()): para un actor de plataforma (SUPER_ADMIN/
        // SUPERVISOR), actor.getTienda() siempre es null (no tienen tienda propia) — usarlo
        // directo dejaba la orden sin tienda asignada, invisible después para findById(id,
        // actor)/findAll (scopeId ya no la encuentra porque o.getTienda() es null pero el
        // scope del actor no lo es). Mismo bug ya corregido en Product/Category/ModificadorGrupo.
        Tienda tiendaOrden = tenantScope.tiendaForWrite(actor);
        if (tiendaOrden == null && tenantScope.isPlatformActor(actor)) {
            throw new IllegalStateException("Elige una tienda para poder abrir una orden");
        }

        // Sin mesa, los datos obligatorios dependen del tipo:
        //   PARA_LLEVAR / COMER_AQUI (el cliente está en caja) → nombre;
        //   RECOGER (viene por él) → nombre y teléfono;
        //   DOMICILIO → nombre, teléfono y dirección.
        String clienteNombre = req.getClienteNombre() != null ? req.getClienteNombre().trim() : "";
        String clienteTelefono = req.getClienteTelefono() != null ? req.getClienteTelefono().trim() : "";
        String tipo = null;
        if (mesa == null) {
            tipo = req.getTipoEntrega() != null && !req.getTipoEntrega().isBlank()
                    ? req.getTipoEntrega().trim().toUpperCase()
                    // Clientes viejos que solo mandan "domicilio": se comportan como antes.
                    : (Boolean.TRUE.equals(req.getDomicilio()) ? "DOMICILIO" : "RECOGER");
            if (!TIPOS_POS.contains(tipo)) throw new IllegalArgumentException("Tipo de pedido no válido");
            // Comer aquí: si la tienda tiene mesas, hay que asignarle una. Sin mesas (p. ej. una plaza
            // comercial con espacios libres), se vende igual, solo con el nombre.
            if ("COMER_AQUI".equals(tipo) && tiendaOrden != null
                    && mesaRepository.existsByTiendaIdAndIsActiveTrue(tiendaOrden.getId())) {
                throw new IllegalArgumentException("Elige la mesa donde se va a sentar");
            }
        } else if ("COMER_AQUI".equalsIgnoreCase(req.getTipoEntrega() != null ? req.getTipoEntrega().trim() : "")) {
            // "Comer aquí" desde Para llevar: el cliente pide en caja y se le asigna mesa. Es una
            // orden de mesa normal; se conserva el tipo (y el nombre, si lo dieron) como referencia.
            tipo = "COMER_AQUI";
        }
        boolean domicilio = "DOMICILIO".equals(tipo);
        com.nexora.restopos.model.CostoEnvio costoElegido = null;
        if (mesa == null) {
            if (clienteNombre.isEmpty()) throw new IllegalArgumentException("El nombre del cliente es obligatorio");
            if ((domicilio || "RECOGER".equals(tipo)) && clienteTelefono.isEmpty()) {
                throw new IllegalArgumentException("El teléfono del cliente es obligatorio");
            }
            if (domicilio) {
                // El costo elegido al capturar el pedido o, sin elegir, el predeterminado.
                costoElegido = costoEnvioService.resolver(tiendaOrden, req.getCostoEnvioId());
                if (costoElegido == null) {
                    throw new IllegalStateException("El administrador no ha configurado el costo de envío a domicilio");
                }
            } else if ("PARA_LLEVAR".equals(tipo) && req.getCostoEnvioId() != null) {
                // Para llevar con envío (opcional): solo si se eligió un costo.
                costoElegido = costoEnvioService.resolver(tiendaOrden, req.getCostoEnvioId());
            }
        }
        com.nexora.restopos.util.Direccion.Partes dir = domicilio
                ? com.nexora.restopos.util.Direccion.resolver(req.getCalle(), req.getColonia(), req.getCodigoPostal(), req.getDireccion(), true)
                : null;
        Orden orden = new Orden();
        orden.setTienda(tiendaOrden);
        orden.setMesa(mesa);
        orden.setMesero(meseroPara(req.getMeseroId(), tiendaOrden, actor));
        orden.setNumeroComensales(req.getNumeroComensales() != null ? req.getNumeroComensales() : 1);
        orden.setNotas(req.getNotas());
        // Solo tiene sentido sin mesa (para llevar) — una orden de mesa no se entrega a
        // ninguna dirección, así que se ignora si llega junto con un mesaId.
        // La dirección solo se guarda a domicilio (en los demás tipos no se entrega a ningún lado).
        ponerDireccion(orden, dir);
        orden.setClienteNombre(mesa == null || ("COMER_AQUI".equals(tipo) && !clienteNombre.isEmpty()) ? clienteNombre : null);
        orden.setClienteTelefono(mesa == null && !clienteTelefono.isEmpty() ? clienteTelefono : null);
        // Cliente registrado en la página web: el elegido al autocompletar o el de ese teléfono.
        Cliente registrado = clienteDelPedido(req.getClienteId(), tiendaOrden, clienteTelefono);
        if (registrado != null) {
            orden.setCliente(registrado);
            // A domicilio con otra dirección: se le actualiza (la última dirección que usó).
            if (domicilio && dir != null && dir.completa() != null) {
                registrado.setCalle(dir.calle());
                registrado.setColonia(dir.colonia());
                registrado.setCodigoPostal(dir.codigoPostal());
                registrado.setDireccion(dir.completa());
                clienteRepository.save(registrado);
            }
        }
        // Directorio de clientes: su ficha se queda con los datos de este pedido (para el siguiente).
        if (mesa == null) {
            orden.setClienteDirectorio(guardarEnDirectorio(tiendaOrden, req.getClienteDirectorioId(), clienteNombre, clienteTelefono, dir));
        }
        // DOMICILIO: aparece en la pantalla de Entregas para que un repartidor la lleve.
        orden.setTipoEntrega(tipo);
        orden.setCostoEnvioId(costoElegido != null ? costoElegido.getId() : null);
        // Sin seguimiento del repartidor en esta tienda: se cobra y entrega como para llevar.
        orden.setSinSeguimiento(domicilio && tiendaOrden != null && Boolean.FALSE.equals(tiendaOrden.getSeguimientoRepartidor()));
        orden.setEstado(OrdenEstado.ABIERTA);
        orden.setNumero(folioService.siguienteNumeroOrden(tiendaOrden));
        Orden saved = ordenRepository.save(orden);

        // El envío entra como una línea más (cargoExtra): así se cobra en la cuenta y sale en el
        // ticket sin tocar CuentaService; ya nace ENTREGADO para que nunca quede "pendiente".
        if (costoElegido != null) {
            agregarCargoEnvio(saved, costoElegido.getCosto(), nombreEnvio(costoElegido));
            recomputeTotals(saved);
            saved = ordenRepository.save(saved);
        }

        for (int i = 1; i <= saved.getNumeroComensales(); i++) {
            Comensal c = new Comensal();
            c.setOrden(saved);
            c.setNumero(i);
            comensalRepository.save(c);
        }

        if (mesa != null) {
            mesa.setEstado(MesaEstado.OCUPADA);
            mesa.setOrdenActiva(saved);
            mesaRepository.save(mesa);
        }
        return saved;
    }

    @Transactional
    public Comensal agregarComensal(Long ordenId, ComensalRequest req, User actor) {
        Orden orden = findById(ordenId, actor);
        ensureModificable(orden);
        // MAX(numero)+1, NO count()+1: tras eliminar un comensal (ver #eliminarComensal) la
        // cuenta de filas restantes ya no coincide con el número más alto usado — contar
        // otra vez produciría un "Comensal N" duplicado si quedó un hueco en medio.
        int siguiente = comensalRepository.findByOrdenIdOrderByNumeroAsc(ordenId).stream()
                .mapToInt(Comensal::getNumero).max().orElse(0) + 1;
        if (orden.getMesa() != null) {
            validarCupo(mesasDe(orden), comensalRepository.findByOrdenIdOrderByNumeroAsc(ordenId).size() + 1, "ya serían");
        }
        Comensal c = new Comensal();
        c.setOrden(orden);
        c.setNumero(siguiente);
        c.setNombre(req.getNombre());
        Comensal saved = comensalRepository.save(c);
        // Personas sentadas = comensales que existen (no el número más alto: si se quitó uno
        // de en medio, "Comensal 4" puede ser apenas la 3a persona).
        orden.setNumeroComensales(comensalRepository.countByOrdenId(ordenId));
        ordenRepository.save(orden);
        return saved;
    }

    /**
     * Elimina un comensal de la orden — pensado para corregir un alta de más (ej. el mesero
     * tocó "+ Agregar" de sobra). Solo se permite si el comensal sigue "vacío": ningún
     * {@link OrdenDetalle} lo referencia todavía, ni activo ni cancelado — una vez que se le
     * pidió algo, borrarlo perdería esa asociación (y con ella, cualquier {@link Cuenta}
     * "por comensal" ya generada a su nombre), así que a partir de ahí ya no se puede quitar.
     *
     * @param ordenId  id de la orden
     * @param comensalId id del comensal a eliminar
     * @param actor    usuario que realiza la eliminación; debe tener acceso a la tienda de la orden
     * @throws IllegalArgumentException si el comensal no existe o no pertenece a esta orden
     * @throws IllegalStateException si la orden ya está cerrada, o si el comensal ya tiene
     *         algún producto asociado
     */
    @Transactional
    public void eliminarComensal(Long ordenId, Long comensalId, User actor) {
        Orden orden = findById(ordenId, actor);
        ensureModificable(orden);
        Comensal comensal = orden.getComensales().stream()
                .filter(c -> c.getId().equals(comensalId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("La orden no tiene ese comensal: " + comensalId));
        if (ordenDetalleRepository.existsByComensalId(comensalId)) {
            throw new IllegalStateException("No se puede quitar un comensal que ya tiene productos asociados");
        }
        // Orden.comensales es mappedBy + orphanRemoval=true: hay que quitarlo de la colección
        // del padre (no borrarlo directo por su propio repositorio) para que Hibernate lo
        // marque huérfano y lo elimine al hacer flush — si se llama comensalRepository.delete()
        // a secas, la colección de `orden` (todavía en el contexto de persistencia con este
        // comensal adentro) lo vuelve a insertar por el cascade=ALL al final de la transacción.
        orden.getComensales().remove(comensal);
        // Sin esto el contador de personas (Mesas, modo rápido, "X de Y lugares") seguía
        // mostrando las de antes de quitarlo.
        orden.setNumeroComensales(orden.getComensales().size());
        ordenRepository.save(orden);
    }

    @Transactional
    public OrdenDetalle agregarItem(Long ordenId, OrdenItemRequest req, User actor) {
        Orden orden = findById(ordenId, actor);
        ensureModificable(orden);
        ensureNoSalioAEntregar(orden);
        BigDecimal descuento = req.getDescuento() != null ? req.getDescuento() : BigDecimal.ZERO;
        if (descuento.signum() > 0 && !tenantScope.isAdminLevel(actor)) {
            throw new org.springframework.security.access.AccessDeniedException("Solo un administrador o supervisor puede aplicar descuentos");
        }

        Product producto = productService.findById(req.getProductoId(), actor);
        if (!Boolean.TRUE.equals(producto.getIsActive()) || !Boolean.TRUE.equals(producto.getDisponible())) {
            throw new IllegalStateException("Producto no disponible: " + producto.getName());
        }
        if (!menuDiaService.enMenuHoy(producto)) {
            throw new IllegalStateException("\"" + producto.getName() + "\" no está en el menú de hoy");
        }

        Comensal comensal = null;
        if (req.getComensalId() != null) {
            comensal = orden.getComensales().stream()
                    .filter(c -> c.getId().equals(req.getComensalId()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Comensal no pertenece a esta orden"));
        }

        OrdenDetalle saved = crearLinea(orden, producto, comensal, req.getCantidad(), descuento,
                req.getObservaciones(), req.getModificadorOpcionIds(), Boolean.TRUE.equals(req.getConsumoLocal()), actor);
        if (descuento.signum() > 0) {
            auditoriaService.log(actor, "DESCUENTO_ITEM", "OrdenDetalle", saved.getId(), null, descuento, saved.getProductoNombre());
        }
        if (orden.getEstado() == OrdenEstado.ABIERTA) orden.setEstado(OrdenEstado.EN_PROCESO);
        orden.setPagadoAt(null); // lo nuevo todavía no está pagado
        recomputeTotals(orden);
        ordenRepository.save(orden);
        return saved;
    }

    /**
     * Crea y guarda una línea de la orden (con sus modificadores ya validados) y la agrega a
     * {@code orden.items}. No recalcula totales: eso lo hace quien la llama. Compartido entre
     * el alta desde el POS ({@link #agregarItem}) y los pedidos de la página web
     * ({@link #crearPedidoWeb}).
     */
    private OrdenDetalle crearLinea(Orden orden, Product producto, Comensal comensal, BigDecimal cantidad,
                                    BigDecimal descuento, String observaciones, List<Long> modificadorOpcionIds,
                                    boolean consumoLocal, User actor) {
        List<ModificadorOpcion> opcionesElegidas = resolverModificadoresElegidos(producto, modificadorOpcionIds);
        BigDecimal cargoLocal = consumoLocalDe(orden, producto, consumoLocal);
        BigDecimal extrasUnitario = opcionesElegidas.stream()
                .map(ModificadorOpcion::getPrecioExtra)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .add(cargoLocal);

        // El subtotal SÍ incluye los extras (es lo que de verdad se cobra); precioUnitario se
        // deja en el precio base del producto para que el ticket pueda desglosar cada extra por
        // separado en vez de fundirlo en un "precio por unidad" que no coincide con el del menú.
        BigDecimal importe = producto.getPrice().add(extrasUnitario).multiply(cantidad);
        if (descuento.compareTo(importe) > 0) {
            throw new IllegalArgumentException(String.format("El descuento no puede pasar del importe del producto ($%,.2f)", importe));
        }
        BigDecimal subtotal = importe.subtract(descuento);

        OrdenDetalle item = new OrdenDetalle();
        item.setOrden(orden);
        item.setComensal(comensal);
        item.setProducto(producto);
        item.setProductoNombre(producto.getName());
        item.setCantidad(cantidad);
        item.setPrecioUnitario(producto.getPrice());
        item.setDescuento(descuento);
        item.setSubtotal(subtotal);
        item.setConsumoLocal(cargoLocal);
        item.setObservaciones(observaciones);
        OrdenDetalle saved = ordenDetalleRepository.save(item);

        for (ModificadorOpcion opcion : opcionesElegidas) {
            OrdenDetalleModificador m = new OrdenDetalleModificador();
            m.setOrdenDetalle(saved);
            m.setGrupoNombre(opcion.getGrupo().getNombre());
            m.setNombre(opcion.getNombre());
            m.setPrecioExtra(opcion.getPrecioExtra());
            ordenDetalleModificadorRepository.save(m);
            saved.getModificadores().add(m);
        }
        // Productos con "Lleva inventario": se descuenta lo vendido (y se agota si llega a 0).
        inventarioVentaService.descontar(saved, cantidad, actor);
        orden.getItems().add(saved);
        return saved;
    }

    /**
     * Consumo local por pieza para una línea del punto de venta: el monto de la tienda si se pidió y
     * la tienda lo tiene activo; si no, 0. Los pedidos en línea nunca lo piden.
     */
    private static BigDecimal consumoLocalDe(Orden orden, Product producto, boolean pedido) {
        Tienda t = orden.getTienda();
        if (!pedido || producto == null || t == null || !Boolean.TRUE.equals(t.getConsumoLocalActivo())
                || t.getConsumoLocalMonto() == null || "WEB".equals(orden.getOrigen())) {
            return BigDecimal.ZERO;
        }
        return t.getConsumoLocalMonto();
    }

    /**
     * Valida y resuelve las {@link ModificadorOpcion} elegidas para un producto: deben existir,
     * estar activas, pertenecer a un grupo activo DE ESE producto, respetar que un grupo
     * {@code UNICO} reciba a lo más una opción, y que todo grupo {@code obligatorio} reciba al
     * menos una — antes de dejar agregar el producto a la orden.
     */
    private List<ModificadorOpcion> resolverModificadoresElegidos(Product producto, List<Long> modificadorOpcionIds) {
        List<Long> ids = modificadorOpcionIds != null ? modificadorOpcionIds.stream().filter(java.util.Objects::nonNull).toList() : List.of();
        // Un id repetido es la misma opción pedida varias veces (Cebolla x3): solo en grupos que lo permiten.
        List<Long> distintos = ids.stream().distinct().toList();
        List<ModificadorOpcion> encontradas = distintos.isEmpty() ? List.of() : modificadorOpcionRepository.findAllById(distintos);
        if (encontradas.size() != distintos.size()) {
            throw new IllegalArgumentException("Una o más opciones de modificador no existen");
        }
        Map<Long, ModificadorOpcion> porId = encontradas.stream().collect(Collectors.toMap(ModificadorOpcion::getId, o -> o));
        List<ModificadorOpcion> elegidas = ids.stream().map(porId::get).toList();

        List<ModificadorGrupo> grupos = modificadorGrupoRepository
                .findAllByProductoIdAndIsActiveTrueOrderByOrdenAscIdAsc(producto.getId());
        Set<Long> idsGruposValidos = grupos.stream().map(ModificadorGrupo::getId).collect(Collectors.toSet());
        for (ModificadorOpcion opcion : elegidas) {
            if (!Boolean.TRUE.equals(opcion.getIsActive()) || !idsGruposValidos.contains(opcion.getGrupo().getId())) {
                throw new IllegalArgumentException("La opción \"" + opcion.getNombre() + "\" no pertenece a este producto");
            }
        }

        Map<Long, List<ModificadorOpcion>> elegidasPorGrupo = elegidas.stream()
                .collect(Collectors.groupingBy(o -> o.getGrupo().getId()));
        for (ModificadorGrupo grupo : grupos) {
            List<ModificadorOpcion> deEsteGrupo = elegidasPorGrupo.getOrDefault(grupo.getId(), List.of());
            if (Boolean.TRUE.equals(grupo.getObligatorio()) && deEsteGrupo.isEmpty()) {
                throw new IllegalArgumentException("Debes elegir una opción de \"" + grupo.getNombre() + "\"");
            }
            if (grupo.getTipo() == ModificadorGrupoTipo.UNICO && deEsteGrupo.size() > 1) {
                throw new IllegalArgumentException("\"" + grupo.getNombre() + "\" solo admite una opción");
            }
            boolean repite = deEsteGrupo.stream().map(ModificadorOpcion::getId).distinct().count() < deEsteGrupo.size();
            boolean puedeRepetir = grupo.getTipo() == ModificadorGrupoTipo.MULTIPLE && Boolean.TRUE.equals(grupo.getPermiteRepetir());
            if (repite && !puedeRepetir) {
                throw new IllegalArgumentException("En \"" + grupo.getNombre() + "\" no se puede repetir la misma opción");
            }
            if (deEsteGrupo.size() > 50) {
                throw new IllegalArgumentException("En \"" + grupo.getNombre() + "\" son demasiadas piezas");
            }
            if (grupo.getTipo() == ModificadorGrupoTipo.MULTIPLE && grupo.getMaxSelecciones() != null
                    && deEsteGrupo.size() > grupo.getMaxSelecciones()) {
                throw new IllegalArgumentException("En \"" + grupo.getNombre() + "\" puedes elegir máximo "
                        + grupo.getMaxSelecciones() + (grupo.getMaxSelecciones() == 1 ? " opción" : " opciones"));
            }
        }
        return elegidas;
    }

    /**
     * Edita una línea ya agregada: comensal, cantidad, notas y modificadores (el producto no —
     * para eso se cancela y se agrega otro). Reglas:
     * <ul>
     *   <li>Lo ya incluido en una cuenta no se puede deshacer: la cantidad no baja de
     *       {@code cantidadFacturada}, y si ya se facturó algo no se tocan los modificadores
     *       (cambiarían el precio de lo ya cobrado).</li>
     *   <li>Si cocina ya lo entregó (ENTREGADO_MESERO/ENTREGADO) solo se puede reasignar el
     *       comensal o bajar la cantidad: lo que haya que preparar de nuevo va como producto nuevo,
     *       para que sí le aparezca a cocina como pendiente.</li>
     * </ul>
     */
    @Transactional
    public OrdenDetalle editarItem(Long ordenId, Long itemId, OrdenItemUpdateRequest req, User actor) {
        Orden orden = findById(ordenId, actor);
        ensureModificable(orden);
        OrdenDetalle item = findItem(orden, itemId);
        if (item.getEstado() == OrdenDetalleEstado.CANCELADO) {
            throw new IllegalStateException("No se puede editar un producto cancelado");
        }
        if (Boolean.TRUE.equals(item.getCargoExtra())) {
            throw new IllegalStateException("El cargo de envío no se edita: cancélalo si no aplica");
        }

        Comensal comensal = null;
        if (req.getComensalId() != null) {
            comensal = orden.getComensales().stream()
                    .filter(c -> c.getId().equals(req.getComensalId()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Comensal no pertenece a esta orden"));
        }

        BigDecimal facturada = item.getCantidadFacturada();
        if (req.getCantidad().compareTo(facturada) < 0) {
            throw new IllegalStateException("La cantidad no puede ser menor a la ya incluida en una cuenta ("
                    + facturada.stripTrailingZeros().toPlainString() + ")");
        }

        String nuevasObs = req.getObservaciones() != null && !req.getObservaciones().isBlank()
                ? req.getObservaciones().trim() : null;
        boolean cambiaObs = !java.util.Objects.equals(nuevasObs, item.getObservaciones());
        boolean subeCantidad = req.getCantidad().compareTo(item.getCantidad()) > 0;
        boolean cambiaOpciones = req.getModificadorOpcionIds() != null;
        boolean cambiaMods = cambiaOpciones;
        boolean teniaLocal = item.getConsumoLocal() != null && item.getConsumoLocal().signum() > 0;
        boolean cambiaLocal = req.getConsumoLocal() != null && req.getConsumoLocal() != teniaLocal;
        if (cambiaLocal && item.getCantidadFacturada().signum() > 0) {
            throw new IllegalStateException("No se puede cambiar el consumo local: el producto ya se incluyó en una cuenta");
        }

        if (subeCantidad || cambiaMods) ensureNoSalioAEntregar(orden);
        boolean yaEntregado = item.getEstado() == OrdenDetalleEstado.ENTREGADO_MESERO
                || item.getEstado() == OrdenDetalleEstado.ENTREGADO;
        if (yaEntregado && (subeCantidad || cambiaObs || cambiaMods)) {
            throw new IllegalStateException("Este producto ya salió de cocina: solo puedes cambiar el comensal o bajar la cantidad. "
                    + "Para pedir más, agrégalo como producto nuevo");
        }
        if (cambiaOpciones && item.getProducto() == null) {
            throw new IllegalStateException("No se pueden cambiar los modificadores: el producto ya no existe en el menú");
        }
        if (cambiaMods && facturada.compareTo(BigDecimal.ZERO) > 0) {
            throw new IllegalStateException("No se pueden cambiar los modificadores: el producto ya se incluyó en una cuenta");
        }

        // Supervisor: precio nuevo del platillo en esta línea (el catálogo ya se cambió aparte).
        BigDecimal precioAnterior = item.getPrecioUnitario();
        boolean cambiaPrecio = req.getPrecioUnitario() != null
                && (precioAnterior == null || req.getPrecioUnitario().compareTo(precioAnterior) != 0);
        if (cambiaPrecio) {
            productService.exigirSupervisor(actor);
            BigDecimal nuevo = ProductService.validarPrecioVenta(req.getPrecioUnitario());
            if (facturada.signum() > 0) {
                throw new IllegalStateException("No se puede cambiar el precio: el producto ya se incluyó en una cuenta");
            }
            item.setPrecioUnitario(nuevo);
        }

        String anterior = describirItem(item);

        BigDecimal extrasUnitario;
        if (cambiaOpciones) {
            List<ModificadorOpcion> opciones = resolverModificadoresElegidos(item.getProducto(), req.getModificadorOpcionIds());
            // Se reemplazan las opciones del menú; los extras libres se quedan (van aparte).
            item.getModificadores().removeIf(m -> !Boolean.TRUE.equals(m.getLibre()));
            for (ModificadorOpcion opcion : opciones) {
                OrdenDetalleModificador m = new OrdenDetalleModificador();
                m.setOrdenDetalle(item);
                m.setGrupoNombre(opcion.getGrupo().getNombre());
                m.setNombre(opcion.getNombre());
                m.setPrecioExtra(opcion.getPrecioExtra());
                item.getModificadores().add(m);
            }
        }
        extrasUnitario = item.getModificadores().stream()
                .map(OrdenDetalleModificador::getPrecioExtra)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        // Inventario: subir la cantidad descuenta la diferencia (si alcanza); bajarla la regresa.
        BigDecimal diferencia = req.getCantidad().subtract(item.getCantidad());
        if (diferencia.signum() > 0) inventarioVentaService.descontar(item, diferencia, actor);
        else if (diferencia.signum() < 0) inventarioVentaService.devolver(item, diferencia.negate(), actor, "Cantidad reducida");

        item.setComensal(comensal);
        item.setCantidad(req.getCantidad());
        item.setObservaciones(nuevasObs);
        // Al bajar la cantidad, el descuento nunca puede dejar la línea en negativo.
        if (cambiaLocal) item.setConsumoLocal(consumoLocalDe(orden, item.getProducto(), req.getConsumoLocal()));
        BigDecimal local = item.getConsumoLocal() != null ? item.getConsumoLocal() : BigDecimal.ZERO;
        BigDecimal importe = item.getPrecioUnitario().add(extrasUnitario).add(local).multiply(req.getCantidad());
        item.setDescuento(item.getDescuento().min(importe));
        item.setSubtotal(importe.subtract(item.getDescuento()));
        OrdenDetalle saved = ordenDetalleRepository.save(item);
        if (subeCantidad) orden.setPagadoAt(null); // lo agregado todavía no está pagado

        recomputeTotals(orden);
        ordenRepository.save(orden);
        auditoriaService.log(actor, "EDITAR_ITEM_ORDEN", "OrdenDetalle", saved.getId(), anterior, describirItem(saved),
                req.getMotivo() != null && !req.getMotivo().isBlank() ? req.getMotivo().trim() : null);
        if (cambiaPrecio) {
            auditoriaService.log(actor, "PRECIO_ITEM_ORDEN", "OrdenDetalle", saved.getId(), precioAnterior, saved.getPrecioUnitario(),
                    "Orden #" + orden.numeroVisible() + " · " + saved.getProductoNombre());
        }
        return saved;
    }

    private String describirItem(OrdenDetalle item) {
        String mods = com.nexora.restopos.util.ModsAgrupados.agrupar(item.getModificadores()).stream()
                .map(m -> m.grupoNombre() + " " + m.nombreConCantidad())
                .collect(Collectors.joining(", "));
        return item.getCantidad().stripTrailingZeros().toPlainString() + "x " + item.getProductoNombre()
                + (item.getConsumoLocal() != null && item.getConsumoLocal().signum() > 0 ? " · consumo local" : "")
                + (item.getComensal() != null ? " · comensal " + item.getComensal().getNumero() : " · compartido")
                + (mods.isEmpty() ? "" : " · " + mods)
                + (item.getObservaciones() != null ? " · nota: " + item.getObservaciones() : "");
    }

    /**
     * Orden del flujo de un producto: solo se avanza, nunca se regresa. CANCELADO no está aquí
     * a propósito: cancelar va por {@link #cancelarItem} (que valida facturación, motivo y deja
     * auditoría), nunca por un cambio de estado directo.
     */
    private static final List<OrdenDetalleEstado> FLUJO_ITEM = List.of(
            OrdenDetalleEstado.PENDIENTE, OrdenDetalleEstado.PREPARANDO, OrdenDetalleEstado.LISTO,
            OrdenDetalleEstado.ENTREGADO_MESERO, OrdenDetalleEstado.ENTREGADO);

    @Transactional
    public OrdenDetalle actualizarEstadoItem(Long ordenId, Long itemId, OrdenDetalleEstado estado, User actor) {
        Orden orden = findById(ordenId, actor);
        OrdenDetalle item = findItem(orden, itemId);
        if (estado == OrdenDetalleEstado.CANCELADO) {
            throw new IllegalArgumentException("Para cancelar un producto usa la opción Cancelar");
        }
        if (orden.getEstado() == OrdenEstado.CANCELADA || item.getEstado() == OrdenDetalleEstado.CANCELADO) {
            throw new IllegalStateException("Este producto (o su orden) está cancelado");
        }
        if (Boolean.TRUE.equals(item.getCargoExtra())) {
            throw new IllegalStateException("El cargo de envío no tiene estado de preparación");
        }
        if (item.getEstado() == estado) return item;
        if (FLUJO_ITEM.indexOf(estado) < FLUJO_ITEM.indexOf(item.getEstado())) {
            throw new IllegalStateException("El producto ya está en \"" + item.getEstado() + "\": no se puede regresar a \"" + estado + "\"");
        }
        item.setEstado(estado);
        if ((estado == OrdenDetalleEstado.ENTREGADO_MESERO || estado == OrdenDetalleEstado.ENTREGADO)
                && item.getEntregadoCocinaAt() == null) {
            item.setEntregadoCocinaAt(LocalDateTime.now());
        }
        OrdenDetalle saved = ordenDetalleRepository.save(item);
        // Ya estaba pagada y solo faltaba entregar: lo último que se entrega cierra la orden.
        if (estado == OrdenDetalleEstado.ENTREGADO && orden.getPagadoAt() != null) marcarPagadaSiCorresponde(orden);
        return saved;
    }

    /** Marca como entregado todo lo que falte de la orden (botón "Ya se entregó" tras cobrar por adelantado). */
    @Transactional
    public Orden entregarTodo(Long ordenId, User actor) {
        Orden orden = findById(ordenId, actor);
        ensureModificable(orden);
        for (OrdenDetalle item : List.copyOf(orden.getItems())) { // copia: entregar lo último cierra la orden
            if (item.getEstado() != OrdenDetalleEstado.CANCELADO && item.getEstado() != OrdenDetalleEstado.ENTREGADO
                    && !Boolean.TRUE.equals(item.getCargoExtra())) {
                actualizarEstadoItem(ordenId, item.getId(), OrdenDetalleEstado.ENTREGADO, actor);
            }
        }
        return findById(ordenId, actor);
    }

    @Transactional
    public void cancelarItem(Long ordenId, Long itemId, String motivo, User actor) {
        Orden orden = findById(ordenId, actor);
        ensureModificable(orden);
        OrdenDetalle item = findItem(orden, itemId);
        if (item.getEstado() == OrdenDetalleEstado.CANCELADO) {
            throw new IllegalStateException("Este producto ya está cancelado");
        }
        if (item.getCantidadFacturada().compareTo(BigDecimal.ZERO) > 0) {
            throw new IllegalStateException("No se puede cancelar: ya se incluyó en una cuenta");
        }
        OrdenDetalleEstado anterior = item.getEstado();
        item.setEstado(OrdenDetalleEstado.CANCELADO);
        ordenDetalleRepository.save(item);
        inventarioVentaService.devolver(item, item.getCantidad(), actor, "Cancelado");
        recomputeTotals(orden);
        ordenRepository.save(orden);
        auditoriaService.log(actor, "CANCELAR_ITEM_ORDEN", "OrdenDetalle", item.getId(), anterior, item.getEstado(), motivo);
        marcarPagadaSiCorresponde(orden); // era lo único que faltaba de una orden ya cobrada
    }

    @Transactional
    public void cancelar(Long ordenId, String motivo, User actor) {
        Orden orden = findById(ordenId, actor);
        if (orden.getEstado() == OrdenEstado.CANCELADA) throw new IllegalStateException("Esta orden ya está cancelada");
        if (orden.getEstado() == OrdenEstado.PAGADA) throw new IllegalStateException("No se puede cancelar: la orden ya se cobró y se cerró");
        // Cualquier pago vigente bloquea, también un abono parcial: el dinero está en la caja.
        if (pagoRepository.netoPorOrden(ordenId).signum() > 0) {
            throw new IllegalStateException("No se puede cancelar: la orden tiene pagos vigentes. Primero un administrador debe cancelarlos, con su motivo");
        }
        OrdenEstado anterior = orden.getEstado();
        // Sus cuentas pendientes ya no se van a cobrar: se cancelan con ella.
        for (Cuenta cuenta : cuentaRepository.findByOrdenIdOrderByCreatedAtAsc(ordenId)) {
            if (cuenta.getEstado() != CuentaEstado.PENDIENTE) continue;
            for (CuentaDetalle cd : cuenta.getItems()) {
                OrdenDetalle linea = cd.getOrdenDetalle();
                linea.setCantidadFacturada(linea.getCantidadFacturada().subtract(cd.getCantidad()));
                ordenDetalleRepository.save(linea);
            }
            cuenta.setEstado(CuentaEstado.CANCELADA);
            cuentaRepository.save(cuenta);
        }
        // Lo que no se canceló antes regresa al inventario (solo productos con inventario).
        for (OrdenDetalle item : orden.getItems()) {
            if (item.getEstado() != OrdenDetalleEstado.CANCELADO) {
                inventarioVentaService.devolver(item, item.getCantidad(), actor, "Orden cancelada");
            }
        }
        orden.setEstado(OrdenEstado.CANCELADA);
        orden.setCancelledBy(actor);
        orden.setCancelledAt(LocalDateTime.now());
        orden.setMotivoCancelacion(motivo);
        liberarMesa(orden);
        ordenRepository.save(orden);
        auditoriaService.log(actor, "CANCELAR_ORDEN", "Orden", orden.getId(), anterior, orden.getEstado(), motivo);
    }

    /**
     * Avisos informativos del centro de notificaciones: reportes de clientes con problema
     * (últimas 24 h) y envíos a domicilio entregados (últimas 3 h), de la tienda del actor.
     */
    public java.util.Map<String, List<?>> avisosRecientes(User actor) {
        Long scope = tenantScope.scopeId(actor);
        LocalDateTime ahora = LocalDateTime.now();
        return java.util.Map.of(
                "reportes", ordenRepository.findReportesProblemaDesde(scope, ahora.minusHours(24)),
                "entregados", ordenRepository.findEntregadosDesde(scope, ahora.minusHours(3)),
                "tomados", ordenRepository.findTomadosDesde(scope, ahora.minusHours(3)),
                "enCamino", ordenRepository.findEnCaminoDesde(scope, ahora.minusHours(3)),
                "soltados", entregaEventoRepository.findSoltadosDesde(scope, ahora.minusHours(3)).stream()
                        .map(e -> new com.nexora.restopos.dto.AvisoSoltado(e.getOrdenId(),
                                e.getRepartidor() != null ? e.getRepartidor().getName() : null, e.getDetalle(), e.getCreatedAt(),
                                ordenRepository.findById(e.getOrdenId()).map(Orden::numeroVisible).orElse(e.getOrdenId())))
                        .toList(),
                "cuentasPorCobrar", cuentasPorCobrar(actor, scope, ahora.minusHours(12)));
    }

    /**
     * Cuentas generadas y sin cobrar, para avisarle a quien cobra (tiene CASH_CUTS): el mesero
     * imprime la cuenta y el cliente va a pagar a la caja. Los demás reciben la lista vacía.
     */
    private List<com.nexora.restopos.dto.AvisoCuenta> cuentasPorCobrar(User actor, Long scope, LocalDateTime desde) {
        if (actor.getRole() == null || !actor.getRole().getSections().contains(com.nexora.restopos.model.AppSection.CASH_CUTS)) {
            return List.of();
        }
        return cuentaRepository.findPendientesDesde(scope, desde).stream()
                .filter(c -> c.getOrden().getEstado() != OrdenEstado.CANCELADA)
                .map(c -> {
                    Orden o = c.getOrden();
                    String lugar = o.getMesa() != null ? "Mesa " + o.getMesa().getNumero()
                            : etiquetaTipoEntrega(o.getTipoEntrega()) + (o.getClienteNombre() != null ? " · " + o.getClienteNombre() : "");
                    if (c.getComensal() != null) lugar += " · Comensal " + c.getComensal().getNumero();
                    return new com.nexora.restopos.dto.AvisoCuenta(c.getId(), o.getId(),
                            c.getTicketFolio() != null ? c.getTicketFolio() : String.valueOf(c.getId()), lugar, c.getTotal(),
                            c.getCreatedBy() != null ? c.getCreatedBy().getName() : null, c.getCreatedAt());
                })
                .toList();
    }

    /** Llamado por {@link CuentaService} cuando se crea una cuenta: la mesa pasa a "en espera de cobro". */
    public void marcarPendienteDePago(Orden orden) {
        if (orden.getMesa() != null && orden.getMesa().getEstado() == MesaEstado.OCUPADA) {
            for (Mesa mesa : mesasDe(orden)) {
                mesa.setEstado(MesaEstado.PENDIENTE_PAGO);
                mesaRepository.save(mesa);
            }
        }
        if (orden.getEstado() == OrdenEstado.EN_PROCESO || orden.getEstado() == OrdenEstado.LISTA) {
            orden.setEstado(OrdenEstado.PENDIENTE_PAGO);
            ordenRepository.save(orden);
        }
    }

    /** ¿Esta orden se puede pagar antes de recibirla? Para llevar, comer aquí y recoger (no mesa ni domicilio). */
    public static boolean cobroAnticipado(Orden orden) {
        String tipo = orden.getTipoEntrega();
        return "PARA_LLEVAR".equals(tipo) || "COMER_AQUI".equals(tipo) || "RECOGER".equals(tipo)
                || (tipo == null && orden.getMesa() == null)
                || ("DOMICILIO".equals(tipo) && Boolean.TRUE.equals(orden.getSinSeguimiento()));
    }

    /** A domicilio con seguimiento del repartidor (pantalla Entregas): él marca la entrega y cobra. */
    public static boolean conRepartidor(Orden orden) {
        return "DOMICILIO".equals(orden.getTipoEntrega()) && !Boolean.TRUE.equals(orden.getSinSeguimiento());
    }

    /**
     * Envío gratis o con costo en un pedido a domicilio del punto de venta: el dueño decide
     * cuándo no se cobra. Gratis deja la línea de envío en $0 con el nombre "Envío a domicilio
     * GRATIS" (así sale en la cuenta y en el ticket); cobrarlo la regresa al costo configurado.
     * Solo mientras el envío no esté en una cuenta.
     */
    @Transactional
    public Orden cambiarEnvioGratis(Long ordenId, boolean gratis, User actor) {
        return cambiarEnvio(ordenId, null, gratis, actor);
    }

    /**
     * Cambia el envío de un pedido a domicilio del punto de venta: otro de los costos de envío de
     * la tienda ({@code costoEnvioId}) o gratis. Sin {@code costoEnvioId} y sin gratis, vuelve a
     * cobrar el que tenía (o el predeterminado, si ese ya no está disponible). Solo mientras el
     * envío no esté en una cuenta; queda en la auditoría (antes → después).
     */
    @Transactional
    public Orden cambiarEnvio(Long ordenId, Long costoEnvioId, boolean gratis, User actor) {
        Orden orden = findById(ordenId, actor);
        ensureModificable(orden);
        if (!"DOMICILIO".equals(orden.getTipoEntrega()) && !"PARA_LLEVAR".equals(orden.getTipoEntrega())) {
            throw new IllegalArgumentException("Solo los pedidos a domicilio o para llevar llevan envío");
        }
        if ("WEB".equals(orden.getOrigen())) {
            throw new IllegalStateException("El envío de un pedido de la página web no se cambia: el cliente ya vio su total");
        }
        OrdenDetalle linea = orden.getItems().stream()
                .filter(i -> Boolean.TRUE.equals(i.getCargoExtra()) && i.getEstado() != OrdenDetalleEstado.CANCELADO)
                .findFirst().orElse(null);
        if (linea != null && linea.getCantidadFacturada().signum() > 0) {
            throw new IllegalStateException("El envío ya está en una cuenta: cancela esa cuenta para cambiarlo");
        }
        com.nexora.restopos.model.CostoEnvio ce = null;
        if (!gratis) {
            if (costoEnvioId != null) {
                ce = costoEnvioService.resolver(orden.getTienda(), costoEnvioId);
            } else {
                try {
                    ce = costoEnvioService.resolver(orden.getTienda(), orden.getCostoEnvioId());
                } catch (IllegalArgumentException yaNoEsta) {
                    ce = costoEnvioService.resolver(orden.getTienda(), null);
                }
            }
            if (ce == null) throw new IllegalStateException("El administrador no ha configurado el costo de envío a domicilio");
        }
        BigDecimal costo = gratis ? BigDecimal.ZERO : ce.getCosto();
        String nombre = gratis ? ENVIO_GRATIS_NOMBRE : nombreEnvio(ce);
        java.util.Map<String, Object> antes = linea != null
                ? AuditoriaService.mapa("envio", linea.getProductoNombre(), "costo", linea.getSubtotal()) : null;
        if (linea == null) {
            agregarCargoEnvio(orden, costo, nombre);
        } else {
            linea.setPrecioUnitario(costo);
            linea.setDescuento(BigDecimal.ZERO);
            linea.setSubtotal(costo.multiply(linea.getCantidad()));
            linea.setProductoNombre(nombre);
            ordenDetalleRepository.save(linea);
        }
        if (ce != null) orden.setCostoEnvioId(ce.getId());
        recomputeTotals(orden);
        Orden saved = ordenRepository.save(orden);
        auditoriaService.log(actor, gratis ? "ENVIO_GRATIS" : "CAMBIO_ENVIO", "Orden", saved.getId(), antes,
                AuditoriaService.mapa("envio", nombre, "costo", costo), gratis ? "Envío gratis" : nombre);
        return saved;
    }

    /**
     * Llamado tras cada pago y tras cada entrega de una orden ya pagada. Si no queda nada por
     * cobrar se registra {@code pagadoAt}, y la orden solo se cierra (y libera la mesa) cuando
     * además ya se entregó todo: pagada y sin entregar sigue abierta, así que cocina la sigue viendo.
     */
    public void marcarPagadaSiCorresponde(Orden orden) {
        marcarPagadaSiCorresponde(orden, null);
    }

    /**
     * Igual que {@link #marcarPagadaSiCorresponde(Orden)}, pero llamado al COMPLETAR un cobro
     * ({@code actorCobro} = quien cobró): si la orden ya quedó pagada y aún hay platillos sin
     * marcar como entregados, se marcan entregados solos y la orden se cierra (libera la mesa).
     * Si ya pagaron, el cliente ya tiene su comida. No aplica a pedidos que se pagan antes de
     * recibirlos (para llevar, comer aquí, recoger) ni a domicilio, porque esos sí siguen en
     * cocina o en camino después de cobrar.
     */
    public void marcarPagadaSiCorresponde(Orden orden, User actorCobro) {
        boolean todoFacturado = orden.getItems().stream()
                .filter(i -> i.getEstado() != OrdenDetalleEstado.CANCELADO)
                .allMatch(i -> i.getCantidadFacturada().compareTo(i.getCantidad()) >= 0);
        List<Cuenta> vigentes = cuentaRepository.findByOrdenIdOrderByCreatedAtAsc(orden.getId()).stream()
                .filter(c -> c.getEstado() != CuentaEstado.CANCELADA)
                .toList();
        boolean todoPagado = !vigentes.isEmpty() && vigentes.stream().allMatch(c -> c.getEstado() == CuentaEstado.PAGADA);
        if (todoFacturado && todoPagado) {
            if (orden.getPagadoAt() == null) orden.setPagadoAt(LocalDateTime.now());
            boolean todoEntregado = orden.getItems().stream()
                    .filter(i -> i.getEstado() != OrdenDetalleEstado.CANCELADO && !Boolean.TRUE.equals(i.getCargoExtra()))
                    .allMatch(i -> i.getEstado() == OrdenDetalleEstado.ENTREGADO);
            if (!todoEntregado && actorCobro != null && seEntregaAlCobrar(orden)) {
                List<String> marcados = entregarPendientes(orden);
                auditoriaService.log(actorCobro, "ENTREGAR_AL_COBRAR", "Orden", orden.getId(), null, String.join(", ", marcados),
                        "Se completó el cobro: lo que faltaba se marcó como entregado");
                todoEntregado = true;
            }
            if (!todoEntregado) {
                // Ya no debe nada, pero sigue en servicio: deja de estar "en espera de cobro".
                if (orden.getMesa() != null && orden.getMesa().getEstado() == MesaEstado.PENDIENTE_PAGO) {
                    for (Mesa mesa : mesasDe(orden)) {
                        mesa.setEstado(MesaEstado.OCUPADA);
                        mesaRepository.save(mesa);
                    }
                }
                if (orden.getEstado() == OrdenEstado.PENDIENTE_PAGO) orden.setEstado(OrdenEstado.EN_PROCESO);
                ordenRepository.save(orden);
                return;
            }
            orden.setEstado(OrdenEstado.PAGADA);
            orden.setClosedAt(LocalDateTime.now());
            liberarMesa(orden);
            ordenRepository.save(orden);
        }
    }

    /** Marca como entregado todo lo que falta (sin cancelados ni cargos). Devuelve "Platillo (ESTADO)" de cada uno. */
    private List<String> entregarPendientes(Orden orden) {
        List<String> marcados = new java.util.ArrayList<>();
        for (OrdenDetalle i : orden.getItems()) {
            if (i.getEstado() == OrdenDetalleEstado.CANCELADO || i.getEstado() == OrdenDetalleEstado.ENTREGADO
                    || Boolean.TRUE.equals(i.getCargoExtra())) continue;
            marcados.add(i.getProductoNombre() + " (" + i.getEstado() + ")");
            i.setEstado(OrdenDetalleEstado.ENTREGADO);
            if (i.getEntregadoCocinaAt() == null) i.setEntregadoCocinaAt(LocalDateTime.now());
            ordenDetalleRepository.save(i);
        }
        return marcados;
    }

    /**
     * Proceso automático (ver CobradasSinEntregarJob): las órdenes que se pagan antes de recibir
     * (para llevar, comer aquí, recoger) y que ya se cobraron hace más de {@code antes} sin que
     * nadie marcara la entrega, se dan por entregadas y se cierran. A domicilio NO: esa entrega
     * la marca el repartidor.
     *
     * @return cuántas órdenes se cerraron
     */
    @Transactional
    public int cerrarCobradasSinEntregar(LocalDateTime antes) {
        int cerradas = 0;
        for (Orden orden : ordenRepository.findByPagadoAtBeforeAndEstadoNotIn(antes, List.of(OrdenEstado.PAGADA, OrdenEstado.CANCELADA))) {
            if (!cobroAnticipado(orden) || conRepartidor(orden)) continue;
            List<String> marcados = entregarPendientes(orden);
            marcarPagadaSiCorresponde(orden);
            if (orden.getEstado() != OrdenEstado.PAGADA) continue; // aún debe algo: no se toca
            auditoriaService.logSistema(orden.getTienda(), "ENTREGAR_AUTOMATICO", "Orden", orden.getId(), null,
                    String.join(", ", marcados), "Cobrada hace más de un día sin marcar la entrega: se cerró sola");
            cerradas++;
        }
        return cerradas;
    }

    /** Al completar el cobro, ¿lo pendiente se da por entregado? Sí en mesa; no si se paga antes de recibir ni a domicilio. */
    private static boolean seEntregaAlCobrar(Orden orden) {
        return !cobroAnticipado(orden) && !"DOMICILIO".equals(orden.getTipoEntrega());
    }

    /** Se canceló un pago de una orden que ya estaba pagada y sin entregar: vuelve a deber. */
    public void reabrirCobro(Orden orden) {
        if (orden.getPagadoAt() == null) return;
        orden.setPagadoAt(null);
        ordenRepository.save(orden);
        marcarPendienteDePago(orden);
    }

    /** Llamado por {@link CuentaService} al cancelar una cuenta pendiente: si ya no queda ninguna cuenta pendiente, regresa la mesa a OCUPADA. */
    public void revertirPendienteDePagoSiCorresponde(Orden orden) {
        if (orden.getMesa() == null || orden.getMesa().getEstado() != MesaEstado.PENDIENTE_PAGO) return;
        boolean hayPendientes = cuentaRepository.findByOrdenIdOrderByCreatedAtAsc(orden.getId()).stream()
                .anyMatch(c -> c.getEstado() == CuentaEstado.PENDIENTE);
        if (!hayPendientes) {
            for (Mesa mesa : mesasDe(orden)) {
                mesa.setEstado(MesaEstado.OCUPADA);
                mesaRepository.save(mesa);
            }
            if (orden.getEstado() == OrdenEstado.PENDIENTE_PAGO) {
                orden.setEstado(OrdenEstado.EN_PROCESO);
                ordenRepository.save(orden);
            }
        }
    }

    /**
     * Mueve una orden de mesa a otra mesa libre de la misma tienda (el cliente se cambió de
     * lugar): la mesa destino toma el estado de la de origen (ocupada / cuenta pedida) y la
     * orden, y la de origen queda libre. Comensales, productos, cuentas y pagos siguen en la
     * misma orden, así que no se pierde nada.
     */
    @Transactional
    public Orden moverMesa(Long ordenId, Long mesaDestinoId, User actor) {
        Orden orden = findById(ordenId, actor);
        ensureModificable(orden);
        Mesa origen = orden.getMesa();
        if (origen == null) throw new IllegalArgumentException("Esta orden no es de mesa");
        if (mesaDestinoId == null) throw new IllegalArgumentException("Elige la mesa a la que se mueve");
        if (origen.getId().equals(mesaDestinoId)) return orden;
        Mesa destino = mesaRepository.findById(mesaDestinoId)
                .filter(m -> Boolean.TRUE.equals(m.getIsActive()))
                .filter(m -> m.getTienda() != null && orden.getTienda() != null && m.getTienda().getId().equals(orden.getTienda().getId()))
                .orElseThrow(() -> new IllegalArgumentException("Mesa no encontrada"));
        if (destino.getOrdenActiva() != null
                || (destino.getEstado() != MesaEstado.DISPONIBLE && destino.getEstado() != MesaEstado.RESERVADA)) {
            throw new IllegalStateException("La mesa " + destino.getNumero() + " no está libre");
        }
        // Las mesas unidas se quedan con la orden: el cupo es el destino más esas.
        List<Mesa> nuevoGrupo = new java.util.ArrayList<>(mesasDe(orden).stream().filter(m -> !m.getId().equals(origen.getId())).toList());
        nuevoGrupo.add(destino);
        validarCupo(nuevoGrupo, Math.max(1, orden.getComensales().size()), "esta orden tiene");
        destino.setEstado(origen.getEstado() == MesaEstado.PENDIENTE_PAGO ? MesaEstado.PENDIENTE_PAGO : MesaEstado.OCUPADA);
        destino.setOrdenActiva(orden);
        mesaRepository.save(destino);
        dejarLibre(origen);
        orden.setMesa(destino);
        Orden saved = ordenRepository.save(orden);
        auditoriaService.log(actor, "MOVER_MESA", "Orden", saved.getId(), "Mesa " + origen.getNumero(), "Mesa " + destino.getNumero(), null);
        return saved;
    }

    private void liberarMesa(Orden orden) {
        if (orden.getMesa() == null) return;
        // La principal y las que se le unieron (ver #unirMesa).
        for (Mesa mesa : mesasDe(orden)) {
            dejarLibre(mesa);
        }
    }

    /**
     * Lugares de un grupo de mesas: la suma de su capacidad (la captura el admin en Mesas).
     * null = sin límite (alguna mesa no tiene capacidad capturada).
     */
    private static Integer lugares(java.util.Collection<Mesa> mesas) {
        int total = 0;
        for (Mesa m : mesas) {
            if (m.getCapacidad() == null || m.getCapacidad() <= 0) return null;
            total += m.getCapacidad();
        }
        return total;
    }

    private static String nombreMesa(Mesa m) {
        return m.getNumero().toLowerCase().startsWith("mesa") ? m.getNumero() : "Mesa " + m.getNumero();
    }

    /**
     * Límite de personas por mesa: no más de los lugares de sus mesas (para sentar más, se une
     * otra mesa). Evita teclear de más (ej. 30 en vez de 3). Mesas sin capacidad: sin límite.
     */
    private static void validarCupo(java.util.Collection<Mesa> mesas, int personas, String que) {
        Integer cupo = lugares(mesas);
        if (cupo != null && personas > cupo) {
            String donde = mesas.size() == 1 ? nombreMesa(mesas.iterator().next()) + " es para " + cupo + (cupo == 1 ? " persona" : " personas")
                    : "Esas mesas son para " + cupo + " personas";
            throw new IllegalStateException(donde + ": " + que + " " + personas + ". Para más personas, une otra mesa.");
        }
    }

    /** Mesas ocupadas por la orden: la principal más las unidas (sin repetir). */
    private List<Mesa> mesasDe(Orden orden) {
        java.util.LinkedHashMap<Long, Mesa> out = new java.util.LinkedHashMap<>();
        if (orden.getMesa() != null) out.put(orden.getMesa().getId(), orden.getMesa());
        if (orden.getId() != null) mesaRepository.findByOrdenActivaId(orden.getId()).forEach(m -> out.putIfAbsent(m.getId(), m));
        return new java.util.ArrayList<>(out.values());
    }

    /**
     * Une otra mesa <b>de la misma zona</b> a la orden de mesa {@code ordenId} (grupo grande o dos
     * mesas que se juntan):
     * <ul>
     *   <li>mesa libre: queda ocupada por esta misma orden;</li>
     *   <li>mesa con su propia orden: sus productos y comensales pasan a esta orden
     *       (comensales renumerados después de los de aquí) y aquella orden, ya vacía, se
     *       cierra como cancelada con el motivo "Unida a la mesa X". No se permite si esa
     *       orden ya tiene cuentas generadas (habría cobros a medias).</li>
     * </ul>
     * Al cobrar o cancelar esta orden se liberan todas sus mesas.
     */
    @Transactional
    public Orden unirMesa(Long ordenId, Long mesaId, User actor) {
        Orden orden = findById(ordenId, actor);
        ensureModificable(orden);
        if (orden.getMesa() == null) throw new IllegalArgumentException("Solo se pueden unir mesas a una orden de mesa");
        if (mesaId == null) throw new IllegalArgumentException("Elige la mesa que se une");
        Mesa mesa = mesaRepository.findById(mesaId)
                .filter(m -> Boolean.TRUE.equals(m.getIsActive()))
                .filter(m -> m.getTienda() != null && orden.getTienda() != null && m.getTienda().getId().equals(orden.getTienda().getId()))
                .orElseThrow(() -> new IllegalArgumentException("Mesa no encontrada"));
        if (mesa.getOrdenActiva() != null && mesa.getOrdenActiva().getId().equals(orden.getId())) {
            throw new IllegalStateException("La mesa " + mesa.getNumero() + " ya está unida a esta orden");
        }
        // Solo se juntan mesas de la misma zona (no se une una de Terraza con una de Salón).
        Long zonaPrincipal = orden.getMesa().getZona() != null ? orden.getMesa().getZona().getId() : null;
        Long zonaMesa = mesa.getZona() != null ? mesa.getZona().getId() : null;
        if (!java.util.Objects.equals(zonaPrincipal, zonaMesa)) {
            throw new IllegalStateException("Solo puedes unir mesas de la misma zona: la mesa " + mesa.getNumero()
                    + " está en " + (mesa.getZona() != null ? mesa.getZona().getNombre() : "otra zona"));
        }
        MesaEstado estadoPrincipal = orden.getMesa().getEstado() == MesaEstado.PENDIENTE_PAGO ? MesaEstado.PENDIENTE_PAGO : MesaEstado.OCUPADA;

        Orden otra = mesa.getOrdenActiva();
        if (otra == null) {
            if (mesa.getEstado() != MesaEstado.DISPONIBLE && mesa.getEstado() != MesaEstado.RESERVADA) {
                throw new IllegalStateException("La mesa " + mesa.getNumero() + " no está disponible");
            }
            mesa.setOrdenActiva(orden);
            mesa.setEstado(estadoPrincipal);
            mesaRepository.save(mesa);
            auditoriaService.log(actor, "UNIR_MESA", "Orden", orden.getId(), null, "Mesa " + mesa.getNumero(), "Mesa libre");
            return orden;
        }

        // La mesa tiene su propia orden: se fusiona en esta.
        Long otraId = otra.getId();
        if (otra.getEstado() == OrdenEstado.PAGADA || otra.getEstado() == OrdenEstado.CANCELADA) {
            throw new IllegalStateException("La orden de la mesa " + mesa.getNumero() + " ya está cerrada");
        }
        boolean otraConCuentas = cuentaRepository.findByOrdenIdOrderByCreatedAtAsc(otraId).stream()
                .anyMatch(c -> c.getEstado() != CuentaEstado.CANCELADA);
        if (otraConCuentas) {
            throw new IllegalStateException("La mesa " + mesa.getNumero() + " ya tiene cuentas generadas: cóbralas o cancélalas antes de unirla");
        }
        boolean estaConCuentasPendientes = cuentaRepository.findByOrdenIdOrderByCreatedAtAsc(orden.getId()).stream()
                .anyMatch(c -> c.getEstado() == CuentaEstado.PENDIENTE);
        int desplazar = orden.getComensales().stream().mapToInt(c -> c.getNumero() == null ? 0 : c.getNumero()).max().orElse(0);
        String mesasOtra = mesasDe(otra).stream().map(Mesa::getNumero).collect(Collectors.joining(", "));

        // Se guarda todo lo pendiente y se mueven productos y comensales en bloque (sin pasar
        // por las colecciones con orphanRemoval, que los borrarían).
        entityManager.flush();
        comensalRepository.moverAOrden(otraId, orden.getId(), desplazar);
        ordenDetalleRepository.moverAOrden(otraId, orden.getId());
        entityManager.clear();

        Orden principal = findById(ordenId, actor);
        Orden vacia = findById(otraId, actor);
        // Las mesas de la otra orden pasan a esta.
        for (Mesa m : mesaRepository.findByOrdenActivaId(otraId)) {
            m.setOrdenActiva(principal);
            m.setEstado(estaConCuentasPendientes ? MesaEstado.PENDIENTE_PAGO : estadoPrincipal);
            mesaRepository.save(m);
        }
        // Los comensales ya se movieron en bloque: se cuentan los que de verdad quedaron (sumar
        // los dos contadores arrastraba cualquier desfase que trajera alguna de las órdenes).
        principal.setNumeroComensales(comensalRepository.countByOrdenId(principal.getId()));
        if (principal.getMesero() == null) principal.setMesero(vacia.getMesero());
        recomputeTotals(principal);
        Orden saved = ordenRepository.save(principal);

        vacia.setEstado(OrdenEstado.CANCELADA);
        vacia.setMotivoCancelacion("Unida a la mesa " + principal.getMesa().getNumero() + " (orden #" + principal.numeroVisible() + ")");
        vacia.setCancelledAt(LocalDateTime.now());
        vacia.setCancelledBy(actor);
        vacia.setClosedAt(LocalDateTime.now());
        vacia.setSubtotal(BigDecimal.ZERO);
        vacia.setTotal(BigDecimal.ZERO);
        ordenRepository.save(vacia);
        auditoriaService.log(actor, "UNIR_MESA", "Orden", saved.getId(), "Orden #" + otraId + " (mesa " + mesasOtra + ")",
                "Orden #" + saved.getId(), "Productos y comensales pasados a esta orden");
        return saved;
    }

    /** Separa una mesa que se había unido a la orden: queda libre (los productos se quedan en la orden). */
    @Transactional
    public Orden separarMesa(Long ordenId, Long mesaId, User actor) {
        Orden orden = findById(ordenId, actor);
        ensureModificable(orden);
        Mesa mesa = mesaRepository.findById(mesaId == null ? -1L : mesaId)
                .filter(m -> m.getOrdenActiva() != null && m.getOrdenActiva().getId().equals(orden.getId()))
                .orElseThrow(() -> new IllegalArgumentException("Esa mesa no está unida a esta orden"));
        if (orden.getMesa() != null && orden.getMesa().getId().equals(mesa.getId())) {
            throw new IllegalStateException("La mesa principal no se separa; usa \"Mover de mesa\"");
        }
        List<Mesa> quedan = mesasDe(orden).stream().filter(m -> !m.getId().equals(mesa.getId())).toList();
        validarCupo(quedan, Math.max(1, orden.getComensales().size()), "al separar quedarían");
        dejarLibre(mesa);
        auditoriaService.log(actor, "SEPARAR_MESA", "Orden", orden.getId(), "Mesa " + mesa.getNumero(), null, null);
        return orden;
    }

    /**
     * Un envío a domicilio que ya salió ("Voy en camino") o ya se entregó no admite productos
     * nuevos ni más cantidad: el repartidor ya va con lo que lleva; algo más es otro pedido.
     */
    private void ensureNoSalioAEntregar(Orden orden) {
        if (conRepartidor(orden) && (orden.getEnCaminoAt() != null || orden.getEntregadaAt() != null)) {
            throw new IllegalStateException("Este pedido ya va en camino: para agregar algo más, haz un pedido nuevo");
        }
    }

    private void ensureModificable(Orden orden) {
        if (orden.getEstado() == OrdenEstado.PAGADA || orden.getEstado() == OrdenEstado.CANCELADA) {
            throw new IllegalStateException("La orden ya está cerrada");
        }
    }

    private OrdenDetalle findItem(Orden orden, Long itemId) {
        return orden.getItems().stream()
                .filter(i -> i.getId().equals(itemId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("La orden no tiene ese producto: " + itemId));
    }

    private void recomputeTotals(Orden orden) {
        BigDecimal subtotal = orden.getItems().stream()
                .filter(i -> i.getEstado() != OrdenDetalleEstado.CANCELADO)
                .map(OrdenDetalle::getSubtotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        orden.setSubtotal(subtotal);
        orden.setTotal(subtotal.subtract(orden.getDescuento()).add(orden.getImpuesto()));
    }
}
