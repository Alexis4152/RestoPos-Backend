package com.nexora.restopos.controller;

import com.nexora.restopos.dto.ApiResponse;
import com.nexora.restopos.dto.TiendaCashCloseRequest;
import com.nexora.restopos.model.Tienda;
import com.nexora.restopos.model.User;
import com.nexora.restopos.repository.TiendaRepository;
import com.nexora.restopos.service.TiendaService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Hora del cierre automático de caja de cada tienda ({@link Tienda#getCashCloseTime()}),
 * bajo {@code /api/cash-cuts/schedule}. Solo el SUPER_ADMIN la ve y la cambia.
 */
@RestController
@RequestMapping("/api/cash-cuts/schedule")
@RequiredArgsConstructor
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class CashCutScheduleController {

    private final TiendaRepository tiendaRepository;
    private final TiendaService tiendaService;

    /** Una tienda con su hora de cierre automático (null = sin cierre automático). */
    public record TiendaCashClose(Long id, String name, Boolean isActive, String cashCloseTime) {
        static TiendaCashClose of(Tienda t) {
            return new TiendaCashClose(t.getId(), t.getName(), t.getIsActive(), t.getCashCloseTime());
        }
    }

    /** Todas las tiendas con su hora de cierre automático, por nombre. */
    @GetMapping
    public ResponseEntity<ApiResponse<List<TiendaCashClose>>> list() {
        return ResponseEntity.ok(ApiResponse.ok(
                tiendaRepository.findAllByOrderByNameAsc().stream().map(TiendaCashClose::of).toList(), null));
    }

    /** Cambia (o quita, con hora vacía) la hora de cierre automático de una tienda. */
    @PutMapping("/{tiendaId}")
    public ResponseEntity<ApiResponse<TiendaCashClose>> update(@PathVariable Long tiendaId,
                                                               @Valid @RequestBody TiendaCashCloseRequest req,
                                                               @AuthenticationPrincipal User actor) {
        Tienda t = tiendaService.updateCashClose(tiendaId, req.getTime(), actor);
        return ResponseEntity.ok(ApiResponse.ok(TiendaCashClose.of(t), "Hora de cierre actualizada"));
    }
}
