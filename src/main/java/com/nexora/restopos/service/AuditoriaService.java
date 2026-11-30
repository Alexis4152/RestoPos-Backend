package com.nexora.restopos.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexora.restopos.model.Auditoria;
import com.nexora.restopos.model.User;
import com.nexora.restopos.repository.AuditoriaRepository;
import com.nexora.restopos.security.TenantScope;
import lombok.RequiredArgsConstructor;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

/**
 * Bitácora de operaciones sensibles (cancelaciones, caja, pagos, etc.), consultable solo por
 * ADMIN/SUPER_ADMIN. {@code before}/{@code after} se serializan a JSON con Jackson; un fallo de
 * serialización nunca debe tronar la operación de negocio que está siendo auditada, así que
 * {@link #log} atrapa cualquier excepción y solo la registra en el log de la aplicación.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AuditoriaService {

    private final AuditoriaRepository auditoriaRepository;
    private final TenantScope tenantScope;
    private final ObjectMapper objectMapper;

    public void log(User actor, String accion, String entidad, Long entidadId, Object before, Object after, String motivo) {
        try {
            Auditoria a = new Auditoria();
            a.setUsuario(actor);
            // La tienda en la que se hizo: la del usuario, o la que eligió el supervisor/super admin.
            com.nexora.restopos.model.Tienda tienda = null;
            try { tienda = actor != null ? tenantScope.tiendaForWrite(actor) : null; } catch (RuntimeException ignored) { /* sin petición */ }
            a.setTienda(tienda != null ? tienda : actor != null ? actor.getTienda() : null);
            a.setAccion(accion);
            a.setEntidad(entidad);
            a.setEntidadId(entidadId);
            a.setValorAnterior(toJson(before));
            a.setValorNuevo(toJson(after));
            a.setMotivo(motivo);
            auditoriaRepository.save(a);
        } catch (RuntimeException e) {
            log.error("No se pudo registrar auditoría ({} {}#{}): {}", accion, entidad, entidadId, e.getMessage());
        }
    }

    /** Registro hecho por un proceso automático (sin usuario): se guarda con la tienda indicada. */
    public void logSistema(com.nexora.restopos.model.Tienda tienda, String accion, String entidad, Long entidadId,
                           Object before, Object after, String motivo) {
        try {
            Auditoria a = new Auditoria();
            a.setTienda(tienda);
            a.setAccion(accion);
            a.setEntidad(entidad);
            a.setEntidadId(entidadId);
            a.setValorAnterior(toJson(before));
            a.setValorNuevo(toJson(after));
            a.setMotivo(motivo);
            auditoriaRepository.save(a);
        } catch (RuntimeException e) {
            log.error("No se pudo registrar auditoría ({} {}#{}): {}", accion, entidad, entidadId, e.getMessage());
        }
    }

    public Page<Auditoria> findAll(Pageable pageable, User actor) {
        return buscar(null, null, null, null, null, pageable, actor);
    }

    /**
     * Bitácora de la tienda en la que actúa el supervisor o super admin, con filtros opcionales:
     * fechas (inclusive), usuario, acción y texto libre (busca en acción, motivo, valores y usuario).
     */
    public Page<Auditoria> buscar(java.time.LocalDate desde, java.time.LocalDate hasta, Long usuarioId, String accion, String q,
                                  Pageable pageable, User actor) {
        java.time.LocalDateTime d = desde != null ? desde.atStartOfDay() : java.time.LocalDateTime.of(2000, 1, 1, 0, 0);
        java.time.LocalDateTime h = hasta != null ? hasta.plusDays(1).atStartOfDay() : java.time.LocalDateTime.of(2999, 1, 1, 0, 0);
        String texto = q == null || q.isBlank() ? "" : "%" + q.trim().toLowerCase() + "%";
        return auditoriaRepository.buscar(tenantScope.scopeId(actor), d, h, usuarioId == null ? 0L : usuarioId,
                accion == null ? "" : accion.trim(), texto, pageable);
    }

    /** Para los filtros: acciones que hay en la bitácora de la tienda y quién las hizo. */
    public java.util.Map<String, Object> opciones(User actor) {
        Long tiendaId = tenantScope.scopeId(actor);
        List<java.util.Map<String, Object>> usuarios = auditoriaRepository.usuarios(tiendaId).stream()
                .map(r -> java.util.Map.<String, Object>of("id", r[0], "name", r[1])).toList();
        return java.util.Map.of("acciones", auditoriaRepository.acciones(tiendaId), "usuarios", usuarios);
    }

    /** Registra y devuelve el resultado (para envolver la llamada al servicio en un controller). */
    public <T> T registrar(User actor, String accion, String entidad, T resultado, Object antes, Object despues) {
        log(actor, accion, entidad, idDe(resultado), antes, despues, null);
        return resultado;
    }

    /** Mapa ordenado {clave: valor} sin los valores vacíos, para guardar solo lo útil. */
    public static java.util.Map<String, Object> mapa(Object... kv) {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) if (kv[i + 1] != null) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }

    private static Long idDe(Object o) {
        if (o == null) return null;
        try {
            Object id = o.getClass().getMethod("getId").invoke(o);
            return id instanceof Number n ? n.longValue() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private String toJson(Object value) {
        if (value == null) return null;
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            return String.valueOf(value);
        }
    }
}
