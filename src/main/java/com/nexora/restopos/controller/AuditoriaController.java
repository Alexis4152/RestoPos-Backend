package com.nexora.restopos.controller;

import com.nexora.restopos.dto.ApiResponse;
import com.nexora.restopos.dto.PageResponse;
import com.nexora.restopos.model.Auditoria;
import com.nexora.restopos.model.User;
import com.nexora.restopos.service.AuditoriaService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Bitácora de auditoría, expuesta bajo {@code /api/audit}. Exclusiva de ADMIN/SUPER_ADMIN. */
@RestController
@RequestMapping("/api/audit")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('SUPERVISOR', 'SUPER_ADMIN')") // sin excepción: ni el admin la ve
public class AuditoriaController {

    private final AuditoriaService auditoriaService;

    /** Bitácora de la tienda elegida, con filtros: fechas, usuario, acción y texto libre. */
    @GetMapping
    public ResponseEntity<ApiResponse<PageResponse<Auditoria>>> list(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate desde,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate hasta,
            @RequestParam(required = false) Long usuarioId,
            @RequestParam(required = false) String accion,
            @RequestParam(required = false) String q,
            @AuthenticationPrincipal User actor) {
        Pageable pageable = PageRequest.of(page, Math.min(Math.max(size, 1), 100));
        Page<Auditoria> result = auditoriaService.buscar(desde, hasta, usuarioId, accion, q, pageable, actor);
        return ResponseEntity.ok(ApiResponse.ok(PageResponse.of(result), null));
    }

    /** Acciones y usuarios que aparecen en la bitácora de la tienda (para los filtros). */
    @GetMapping("/opciones")
    public ResponseEntity<ApiResponse<java.util.Map<String, Object>>> opciones(@AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(auditoriaService.opciones(actor), null));
    }
}
