package com.nexora.restopos.service;

import com.nexora.restopos.model.CostoEnvio;
import com.nexora.restopos.model.Tienda;
import com.nexora.restopos.model.User;
import com.nexora.restopos.repository.CostoEnvioRepository;
import com.nexora.restopos.repository.TiendaInfoRepository;
import com.nexora.restopos.security.TenantScope;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;

/**
 * Costos de envío a domicilio de la tienda ({@link CostoEnvio}): la lista que arma el admin y
 * cuál aplica a cada pedido. Reglas:
 * <ul>
 *   <li>Siempre hay exactamente un predeterminado mientras haya costos; el primero que se agrega
 *       lo es. No se desactiva ni se borra mientras haya otros: antes se elige otro.</li>
 *   <li>El costo único de antes ({@code TiendaInfo.costoEnvioDomicilio}) se convierte en el primer
 *       costo ("Envío") la primera vez que se consulta la lista; desde entonces ese campo es solo un
 *       espejo del predeterminado, que es lo que sigue cobrando la página web.</li>
 * </ul>
 * Todos los cambios quedan en la auditoría.
 */
@Service
@RequiredArgsConstructor
public class CostoEnvioService {

    private final CostoEnvioRepository costoEnvioRepository;
    private final TiendaInfoRepository tiendaInfoRepository;
    private final TenantScope tenantScope;
    private final AuditoriaService auditoriaService;

    /** Todos los costos de la tienda en la que actúa el usuario (activos y desactivados). */
    @Transactional
    public List<CostoEnvio> listar(User actor) {
        Tienda tienda = tiendaRequerida(actor);
        asegurar(tienda);
        return costoEnvioRepository.findByTiendaIdOrderByIdAsc(tienda.getId());
    }

    @Transactional
    public CostoEnvio crear(String nombre, BigDecimal costo, User actor) {
        Tienda tienda = tiendaRequerida(actor);
        asegurar(tienda);
        String n = nombreValido(nombre, tienda.getId(), 0L);
        BigDecimal c = costoValido(costo);
        boolean primero = !costoEnvioRepository.existsByTiendaId(tienda.getId());
        CostoEnvio nuevo = costoEnvioRepository.save(CostoEnvio.builder()
                .tienda(tienda).nombre(n).costo(c).activo(true).predeterminado(primero).build());
        if (primero) sincronizar(tienda);
        auditoriaService.log(actor, "COSTO_ENVIO_CREADO", "CostoEnvio", nuevo.getId(), null,
                AuditoriaService.mapa("nombre", n, "costo", c), null);
        return nuevo;
    }

    @Transactional
    public CostoEnvio editar(Long id, String nombre, BigDecimal costo, User actor) {
        CostoEnvio ce = buscar(id, actor);
        Map<String, Object> antes = AuditoriaService.mapa("nombre", ce.getNombre(), "costo", ce.getCosto());
        ce.setNombre(nombreValido(nombre, ce.getTienda().getId(), ce.getId()));
        ce.setCosto(costoValido(costo));
        CostoEnvio saved = costoEnvioRepository.save(ce);
        if (Boolean.TRUE.equals(saved.getPredeterminado())) sincronizar(saved.getTienda());
        auditoriaService.log(actor, "COSTO_ENVIO_EDITADO", "CostoEnvio", saved.getId(), antes,
                AuditoriaService.mapa("nombre", saved.getNombre(), "costo", saved.getCosto()), null);
        return saved;
    }

    @Transactional
    public CostoEnvio cambiarActivo(Long id, boolean activo, User actor) {
        CostoEnvio ce = buscar(id, actor);
        if (!activo && Boolean.TRUE.equals(ce.getPredeterminado())) {
            throw new IllegalStateException("Elige otro costo como predeterminado antes de desactivar este");
        }
        ce.setActivo(activo);
        CostoEnvio saved = costoEnvioRepository.save(ce);
        auditoriaService.log(actor, activo ? "COSTO_ENVIO_ACTIVADO" : "COSTO_ENVIO_DESACTIVADO", "CostoEnvio", saved.getId(),
                null, null, saved.getNombre());
        return saved;
    }

    @Transactional
    public CostoEnvio predeterminar(Long id, User actor) {
        CostoEnvio ce = buscar(id, actor);
        if (!Boolean.TRUE.equals(ce.getActivo())) throw new IllegalStateException("Activa este costo antes de hacerlo el predeterminado");
        if (Boolean.TRUE.equals(ce.getPredeterminado())) return ce;
        String anterior = null;
        for (CostoEnvio otro : costoEnvioRepository.findByTiendaIdOrderByIdAsc(ce.getTienda().getId())) {
            if (Boolean.TRUE.equals(otro.getPredeterminado())) {
                anterior = otro.getNombre();
                otro.setPredeterminado(false);
                costoEnvioRepository.save(otro);
            }
        }
        // Antes de marcar el nuevo: el índice "uno por tienda" no admite dos a la vez.
        costoEnvioRepository.flush();
        ce.setPredeterminado(true);
        CostoEnvio saved = costoEnvioRepository.save(ce);
        sincronizar(saved.getTienda());
        auditoriaService.log(actor, "COSTO_ENVIO_PREDETERMINADO", "CostoEnvio", saved.getId(), anterior, saved.getNombre(), null);
        return saved;
    }

    @Transactional
    public void borrar(Long id, User actor) {
        CostoEnvio ce = buscar(id, actor);
        Tienda tienda = ce.getTienda();
        boolean hayOtros = costoEnvioRepository.findByTiendaIdOrderByIdAsc(tienda.getId()).size() > 1;
        if (Boolean.TRUE.equals(ce.getPredeterminado()) && hayOtros) {
            throw new IllegalStateException("Elige otro costo como predeterminado antes de borrar este");
        }
        costoEnvioRepository.delete(ce);
        costoEnvioRepository.flush();
        if (Boolean.TRUE.equals(ce.getPredeterminado())) sincronizar(tienda);
        auditoriaService.log(actor, "COSTO_ENVIO_ELIMINADO", "CostoEnvio", ce.getId(),
                AuditoriaService.mapa("nombre", ce.getNombre(), "costo", ce.getCosto()), null, null);
    }

    /**
     * El costo que aplica a un pedido a domicilio de {@code tienda}: el elegido ({@code id}, que
     * debe ser de esa tienda y estar activo) o, sin elegir, el predeterminado.
     *
     * @return null si la tienda no tiene costos de envío
     * @throws IllegalArgumentException si el elegido no existe, es de otra tienda o está desactivado
     */
    @Transactional
    public CostoEnvio resolver(Tienda tienda, Long id) {
        if (tienda == null) return null;
        asegurar(tienda);
        if (id == null) return costoEnvioRepository.findFirstByTiendaIdAndPredeterminadoTrue(tienda.getId()).orElse(null);
        return costoEnvioRepository.findById(id)
                .filter(c -> c.getTienda().getId().equals(tienda.getId()) && Boolean.TRUE.equals(c.getActivo()))
                .orElseThrow(() -> new IllegalArgumentException("Ese costo de envío ya no está disponible: elige otro"));
    }

    /** Costo predeterminado de la tienda, o null si no tiene costos de envío. */
    @Transactional
    public BigDecimal predeterminado(Tienda tienda) {
        CostoEnvio ce = resolver(tienda, null);
        return ce != null ? ce.getCosto() : null;
    }

    // ── internos ─────────────────────────────────────────────────

    /** La primera vez: el costo único de antes pasa a ser el primer costo de la lista ("Envío"). */
    private void asegurar(Tienda tienda) {
        if (costoEnvioRepository.existsByTiendaId(tienda.getId())) return;
        tiendaInfoRepository.findByTiendaId(tienda.getId())
                .map(i -> i.getCostoEnvioDomicilio())
                .filter(c -> c.signum() > 0)
                .ifPresent(c -> costoEnvioRepository.save(CostoEnvio.builder()
                        .tienda(tienda).nombre("Envío").costo(c.setScale(2, RoundingMode.HALF_UP))
                        .activo(true).predeterminado(true).build()));
    }

    /** El campo de antes queda como espejo del predeterminado (lo usa la página web). */
    private void sincronizar(Tienda tienda) {
        BigDecimal pred = costoEnvioRepository.findFirstByTiendaIdAndPredeterminadoTrue(tienda.getId())
                .map(CostoEnvio::getCosto).orElse(null);
        tiendaInfoRepository.findByTiendaId(tienda.getId()).ifPresent(info -> {
            info.setCostoEnvioDomicilio(pred);
            tiendaInfoRepository.save(info);
        });
    }

    private CostoEnvio buscar(Long id, User actor) {
        Tienda tienda = tiendaRequerida(actor);
        return costoEnvioRepository.findById(id)
                .filter(c -> c.getTienda().getId().equals(tienda.getId()))
                .orElseThrow(() -> new IllegalArgumentException("Costo de envío no encontrado"));
    }

    private Tienda tiendaRequerida(User actor) {
        Tienda t = tenantScope.tiendaForWrite(actor);
        if (t == null) throw new IllegalStateException("Elige primero una tienda");
        return t;
    }

    private String nombreValido(String nombre, Long tiendaId, Long id) {
        String n = nombre == null ? "" : nombre.trim().replaceAll("\\s+", " ");
        if (n.isEmpty()) throw new IllegalArgumentException("Escribe el nombre, por ejemplo \"Zona norte\"");
        if (n.length() > CostoEnvio.MAX_NOMBRE) {
            throw new IllegalArgumentException("El nombre no puede tener más de " + CostoEnvio.MAX_NOMBRE + " caracteres");
        }
        if (costoEnvioRepository.existsByTiendaIdAndNombreIgnoreCaseAndIdNot(tiendaId, n, id)) {
            throw new IllegalArgumentException("Ya hay un costo de envío con ese nombre");
        }
        return n;
    }

    private static BigDecimal costoValido(BigDecimal costo) {
        if (costo == null || costo.signum() < 0) throw new IllegalArgumentException("Pon un costo válido, de $0 en adelante");
        if (costo.compareTo(new BigDecimal("99999")) > 0) throw new IllegalArgumentException("El costo no puede ser mayor a $99,999");
        return costo.setScale(2, RoundingMode.HALF_UP);
    }
}
