package com.nexora.restopos.service;

import com.nexora.restopos.dto.MaintenanceDtos;
import com.nexora.restopos.exception.MaintenanceModeException;
import com.nexora.restopos.model.MaintenanceWindow;
import com.nexora.restopos.model.User;
import com.nexora.restopos.repository.MaintenanceWindowRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * Ventanas de mantenimiento de la plataforma (todas las tiendas). Solo el SUPER_ADMIN las
 * administra. Antes de empezar, el login de todos muestra el aviso; durante la ventana solo el
 * SUPER_ADMIN puede entrar y operar (ver MaintenanceInterceptor y AuthService#login/#refreshAccessToken).
 */
@Service
@RequiredArgsConstructor
public class MaintenanceWindowService {

    // MaintenanceInterceptor pregunta en CADA petición si hay una ventana en curso: se guarda la
    // respuesta 15 s para no consultar la base cada vez. Se invalida al programar, prolongar o
    // cancelar, así esos cambios se aplican al momento.
    private static final long CACHE_MS = 15_000;

    private final MaintenanceWindowRepository repository;

    private volatile Optional<MaintenanceWindow> cacheActiva = Optional.empty();
    private volatile long cacheEnMs = 0;

    /** La ventana en curso en este momento (ya empezó y no ha terminado), si la hay. */
    public Optional<MaintenanceWindow> activeNow() {
        long ahoraMs = System.currentTimeMillis();
        if (ahoraMs - cacheEnMs > CACHE_MS) {
            LocalDateTime now = LocalDateTime.now();
            cacheActiva = repository.findFirstByEndAtAfterOrderByStartAtAsc(now).filter(w -> !now.isBefore(w.getStartAt()));
            cacheEnMs = ahoraMs;
        }
        // Se vuelve a comparar con la hora: la ventana pudo terminar dentro de los 15 s.
        LocalDateTime now = LocalDateTime.now();
        return cacheActiva.filter(w -> now.isBefore(w.getEndAt()) && !now.isBefore(w.getStartAt()));
    }

    /** Durante una ventana en curso solo el SUPER_ADMIN entra y opera (para probar); a los demás se les corta. */
    public void assertCanOperate(User user) {
        if (user == null) return;
        if (user.getRole() != null && "SUPER_ADMIN".equals(user.getRole().getName())) return;
        activeNow().ifPresent(w -> { throw new MaintenanceModeException(w.getEndAt()); });
    }

    /** La ventana en curso o la próxima programada (para el aviso del login y la pantalla del super admin). */
    @Transactional(readOnly = true)
    public Optional<MaintenanceDtos.View> current() {
        return repository.findFirstByEndAtAfterOrderByStartAtAsc(LocalDateTime.now()).map(this::toView);
    }

    @Transactional
    public MaintenanceDtos.View schedule(MaintenanceDtos.Create req, User actor) {
        if (!req.getEndAt().isAfter(req.getStartAt())) {
            throw new IllegalArgumentException("La hora de fin debe ser posterior a la de inicio");
        }
        if (repository.findFirstByEndAtAfterOrderByStartAtAsc(LocalDateTime.now()).isPresent()) {
            throw new IllegalStateException("Ya hay una ventana de mantenimiento programada o en curso");
        }
        MaintenanceWindow saved = repository.save(MaintenanceWindow.builder()
                .startAt(req.getStartAt()).endAt(req.getEndAt()).createdBy(actor).build());
        cacheEnMs = 0;
        return toView(saved);
    }

    /** Prolonga una ventana en curso o programada a una hora de fin posterior (la única edición permitida). */
    @Transactional
    public MaintenanceDtos.View extend(Long id, MaintenanceDtos.Extend req, User actor) {
        MaintenanceWindow w = repository.findById(id).orElseThrow(() -> new IllegalArgumentException("Ventana no encontrada: " + id));
        if (!w.getEndAt().isAfter(LocalDateTime.now())) {
            throw new IllegalArgumentException("Esta ventana ya terminó, no se puede prolongar");
        }
        if (!req.getEndAt().isAfter(w.getEndAt())) {
            throw new IllegalArgumentException("La nueva hora de fin debe ser posterior a la actual");
        }
        w.setEndAt(req.getEndAt());
        w.setUpdatedBy(actor);
        MaintenanceWindow saved = repository.save(w);
        cacheEnMs = 0;
        return toView(saved);
    }

    /**
     * Termina YA una ventana en curso (el mantenimiento acabó antes de lo previsto): su hora de fin
     * pasa a ser este momento y el sistema se desbloquea para todos al instante (se invalida la
     * caché). La ventana queda en el historial con su hora real de cierre.
     *
     * @throws IllegalArgumentException si la ventana no existe, todavía no empieza (esa se
     *         cancela) o ya terminó
     */
    @Transactional
    public MaintenanceDtos.View finishNow(Long id, User actor) {
        MaintenanceWindow w = repository.findById(id).orElseThrow(() -> new IllegalArgumentException("Ventana no encontrada: " + id));
        LocalDateTime now = LocalDateTime.now();
        if (w.getStartAt().isAfter(now)) {
            throw new IllegalArgumentException("Esta ventana todavía no empieza; cancélala en lugar de terminarla");
        }
        if (!w.getEndAt().isAfter(now)) {
            throw new IllegalArgumentException("Esta ventana ya terminó");
        }
        w.setEndAt(now);
        w.setUpdatedBy(actor);
        MaintenanceWindow saved = repository.save(w);
        cacheEnMs = 0;
        return toView(saved);
    }

    /**
     * Cancela una ventana que todavía no empieza. Ya en curso no se cancela (se borraría del
     * historial): se termina con {@link #finishNow}.
     */
    @Transactional
    public void cancel(Long id, User actor) {
        MaintenanceWindow w = repository.findById(id).orElseThrow(() -> new IllegalArgumentException("Ventana no encontrada: " + id));
        if (!w.getStartAt().isAfter(LocalDateTime.now())) {
            throw new IllegalArgumentException("Esta ventana ya empezó, no se puede cancelar");
        }
        repository.delete(w);
        cacheEnMs = 0;
    }

    private MaintenanceDtos.View toView(MaintenanceWindow w) {
        LocalDateTime now = LocalDateTime.now();
        boolean activa = !now.isBefore(w.getStartAt()) && now.isBefore(w.getEndAt());
        return MaintenanceDtos.View.builder()
                .id(w.getId()).startAt(w.getStartAt()).endAt(w.getEndAt())
                .phase(activa ? "ACTIVE" : "SCHEDULED")
                .build();
    }
}
